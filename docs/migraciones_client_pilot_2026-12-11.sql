-- Migraciones 2 y 3 del rol client_pilot (la 1, client_pilot_enum, ya está aplicada).
-- Pegar completo en el SQL Editor de Supabase y ejecutar. Todo va en una transacción: si algo falla, no cambia nada.
begin;

-- ===== 20261211000200_client_pilot_access =====
-- Piloto del cliente (client_pilot): miembro de una organización cliente que solo lee los proyectos
-- a los que el admin lo asignó (y el sitio, activos e inspecciones de esos proyectos). No ve daños ni comenta.

-- Sin lista de roles, is_org_member equivale a los roles de lectura del cliente: el piloto queda fuera
-- de toda regla que use el valor por defecto (can_see_finding, comentarios, etc.).
create or replace function private.is_org_member(o uuid, roles public.org_member_role[] default null) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.organization_members m
    join public.profiles p on p.id = m.user_id
    where m.organization_id = o and m.user_id = (select auth.uid()) and p.is_active
      and m.role = any (coalesce(roles, array['client_manager', 'client_viewer']::public.org_member_role[])));
$$;

-- Piloto activo, miembro client_pilot de la organización del proyecto y asignado a él
create or replace function private.is_client_pilot_assigned(p uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1 from public.project_assignments a
    join public.projects pj on pj.id = a.project_id
    join public.organization_members m on m.organization_id = pj.organization_id and m.user_id = a.user_id
    join public.profiles pr on pr.id = a.user_id
    where a.project_id = p and a.user_id = (select auth.uid()) and pr.is_active
      and m.role = 'client_pilot');
$$;
revoke execute on function private.is_client_pilot_assigned(uuid) from public, anon;
grant execute on function private.is_client_pilot_assigned(uuid) to authenticated;

create or replace function private.can_read_project(p uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select private.is_admin() or private.is_assigned(p)
    or private.is_org_member(private.org_of_project(p))
    or private.is_client_pilot_assigned(p);
$$;

create or replace function private.can_read_org(o uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select private.is_admin() or private.is_org_member(o) or exists (
    select 1 from public.project_assignments a
    join public.projects pj on pj.id = a.project_id
    join public.profiles pr on pr.id = a.user_id
    where a.user_id = (select auth.uid()) and pr.is_active
      and pr.platform_role in ('technician', 'service') and pj.organization_id = o)
  or exists (
    select 1 from public.project_assignments a
    join public.projects pj on pj.id = a.project_id
    join public.profiles pr on pr.id = a.user_id
    join public.organization_members m on m.organization_id = pj.organization_id and m.user_id = a.user_id
    where a.user_id = (select auth.uid()) and pr.is_active
      and m.role = 'client_pilot' and pj.organization_id = o);
$$;

create or replace function private.guard_assignment() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if not exists (select 1 from public.profiles p where p.id = new.user_id and p.platform_role in ('technician', 'service'))
     and not exists (
       select 1 from public.organization_members m
       join public.projects pj on pj.organization_id = m.organization_id
       where pj.id = new.project_id and m.user_id = new.user_id and m.role = 'client_pilot') then
    raise exception 'solo se asigna personal técnico o de servicio, o un piloto de la organización del proyecto' using errcode = 'P0001';
  end if;
  return new;
end $$;
-- También al cambiar de proyecto: mover la asignación de un piloto a un proyecto de otra organización se rechaza
drop trigger project_assignments_guard on public.project_assignments;
create trigger project_assignments_guard before insert or update of user_id, project_id on public.project_assignments
  for each row execute function private.guard_assignment();

drop policy assignments_select on public.project_assignments;
create policy assignments_select on public.project_assignments for select to authenticated
  using (private.is_admin() or (user_id = (select auth.uid()) and (
    exists (select 1 from public.profiles pr where pr.id = project_assignments.user_id and pr.is_active
      and pr.platform_role in ('technician', 'service'))
    or exists (select 1 from public.profiles pr
      join public.organization_members m on m.user_id = pr.id
      where pr.id = project_assignments.user_id and pr.is_active and m.role = 'client_pilot'
        and m.organization_id = (select pj.organization_id from public.projects pj
          where pj.id = project_assignments.project_id)))));

-- Al dejar de ser piloto (cambio de rol o salida de la organización) se borran sus asignaciones en ella
create or replace function private.drop_pilot_assignments() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if old.role = 'client_pilot' and (tg_op = 'DELETE' or new.role <> 'client_pilot') then
    delete from public.project_assignments a
    using public.projects pj
    where pj.id = a.project_id and pj.organization_id = old.organization_id and a.user_id = old.user_id;
  end if;
  return null;
end $$;
create trigger organization_members_drop_pilot_assignments after update of role or delete on public.organization_members
  for each row execute function private.drop_pilot_assignments();

-- El piloto no lee ni edita comentarios (no ve daños ni al personal de NEXUS): se sustituye can_read_project
-- por admin, personal asignado o miembro de lectura de la organización (definiciones vigentes: 20261117000100).
drop policy comments_select on public.comments;
create policy comments_select on public.comments for select to authenticated
  using ((private.is_admin() or private.is_assigned(project_id) or private.is_org_member(private.org_of_project(project_id)))
    and not private.inspection_hidden(inspection_id)
    and (finding_id is null or exists (select 1 from public.findings f where f.id = finding_id)));
drop policy comments_update on public.comments;
create policy comments_update on public.comments for update to authenticated
  using (author_id = (select auth.uid())
    and (private.is_admin() or private.is_assigned(project_id) or private.is_org_member(private.org_of_project(project_id)))
    and not private.inspection_is_deleting(inspection_id)
    and (finding_id is null or exists (select 1 from public.findings f where f.id = comments.finding_id)))
  with check (author_id = (select auth.uid())
    and (finding_id is null or exists (select 1 from public.findings f where f.id = comments.finding_id)));

-- ===== 20261211000300_client_pilot_ai_runs =====
-- El piloto del cliente no ve daños: tampoco el conteo de la IA (ai_runs.findings_count).
-- ai_runs_select seguía a la visibilidad de la foto (definición vigente: 20261118000200), y el piloto lee las
-- capturas de su proyecto asignado. Se exige además admin, personal asignado (técnico o servicio: el worker de IA)
-- o miembro de lectura de la organización (is_org_member sin roles excluye a client_pilot desde 20261211000200).
drop policy ai_runs_select on public.ai_runs;
create policy ai_runs_select on public.ai_runs for select to authenticated
  using (exists (select 1 from public.captures c where c.id = capture_id
    and (private.is_admin() or private.is_assigned(c.project_id)
      or private.is_org_member(private.org_of_project(c.project_id)))));

-- Registro en el historial de migraciones (como lo haría apply_migration)
insert into supabase_migrations.schema_migrations (version, name)
values ('20261212051000', 'client_pilot_access'), ('20261212051100', 'client_pilot_ai_runs');

commit;

-- Verificación (esperado: true | true | 2)
select to_regprocedure('private.is_client_pilot_assigned(uuid)') is not null as funcion_piloto,
       exists (select 1 from pg_trigger where tgname = 'organization_members_drop_pilot_assignments') as trigger_piloto,
       (select count(*) from supabase_migrations.schema_migrations where name in ('client_pilot_access', 'client_pilot_ai_runs')) as registradas;
