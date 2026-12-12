-- Carga del catálogo de parques (carpeta parques_mexico_2026-12-11) en la organización nexus-01.
-- Lee de private.cat_sites y private.cat_wtgm (ya cargadas y verificadas en producción).
-- Todo ocurre en un solo bloque: si algo falla, no cambia nada.
-- No toca el parque «NEXUS» ni su inspección. Se detiene si el catálogo tuviera inspecciones o proyectos.
do $$
declare v_org uuid; v_nexus uuid; v_bad int;
begin
  select id into v_org from public.organizations where slug = 'nexus-01';
  if v_org is null then raise exception 'no existe la organización nexus-01'; end if;
  select id into v_nexus from public.sites where organization_id = v_org and name = 'NEXUS';
  if v_nexus is null then raise exception 'no se encontró el parque NEXUS'; end if;
  if (select count(*) from private.cat_sites) <> 79 then raise exception 'la tabla de preparación no tiene 79 parques'; end if;

  -- Altura de buje anterior por parque, solo para los que la carpeta no trae
  create temp table old_hub on commit drop as
    select case k when 'oaxaca i' then 'oaxaca 1' when 'palo alto mx' then 'palo alto' when 'san jacinto mx' then 'san jacinto'
                  when 'granja sedena' then 'sedena' when 'coahuila' then 'eolica de coahuila' else k end as k, hub
    from (
      select trim(lower(regexp_replace(translate(s.name,'ÁÉÍÓÚÜÑáéíóúüñ','AEIOUUNaeiouun'),'[^A-Za-z0-9]+',' ','g'))) as k,
             max(w.hub_height_m) as hub
      from public.sites s join public.assets a on a.site_id = s.id join public.wind_turbine_specs w on w.asset_id = a.id
      where s.organization_id = v_org group by 1) x;

  select count(*) into v_bad from public.assets a join public.inspections i on i.asset_id = a.id
    where a.organization_id = v_org and a.site_id is distinct from v_nexus;
  if v_bad > 0 then raise exception 'hay % inspecciones en máquinas del catálogo; no se borra', v_bad; end if;
  select count(*) into v_bad from public.project_sites ps join public.sites s on s.id = ps.site_id
    where s.organization_id = v_org and s.id is distinct from v_nexus;
  if v_bad > 0 then raise exception 'hay % parques del catálogo ligados a proyectos; no se borra', v_bad; end if;

  delete from public.assets where organization_id = v_org and site_id is distinct from v_nexus;  -- specs en cascada
  delete from public.sites where organization_id = v_org and id is distinct from v_nexus;

  insert into public.sites (id, organization_id, kind, name, state, city, lat, lon)
    select id, v_org, 'wind_farm', name, state, city, lat, lon from private.cat_sites;

  create temp table new_assets on commit drop as
    select gen_random_uuid() as id, c.id as site_id, t.ord, t.name
    from private.cat_sites c
    cross join lateral (
      select n.name, n.ord from unnest(c.names) with ordinality as n(name, ord) where c.names is not null
      union all
      select c.pfx || case when length(g::text) < c.width then lpad(g::text, c.width, '0') else g::text end, g - c.start + 1
      from generate_series(c.start, c.start + c.n - 1) g where c.names is null
    ) t;
  insert into public.assets (id, organization_id, site_id, kind, name, code)
    select id, v_org, site_id, 'wind_turbine', name, replace(name, ' ', '') from new_assets order by site_id, ord;
  insert into public.wind_turbine_specs (asset_id, manufacturer, model, hub_height_m, rotor_diameter_m, blade_length_m, wtgm)
    select a.id, c.manufacturer, c.model, coalesce(c.hub, o.hub), c.rotor, c.blade, w.doc
    from new_assets a join private.cat_sites c on c.id = a.site_id
    left join old_hub o on o.k = c.norm left join private.cat_wtgm w on w.k = c.wtgm_k;

  if (select count(*) from public.assets where organization_id = v_org) <> 3529 then
    raise exception 'conteo de máquinas inesperado; se revierte';
  end if;

  drop table private.cat_wtgm, private.cat_sites;
end $$;

-- Verificación (esperado: 80 | 3529 | 3528 | 339 | 80 | las mismas inspecciones que antes)
select
  (select count(*) from public.sites s join public.organizations o on o.id=s.organization_id and o.slug='nexus-01') as sitios,
  (select count(*) from public.assets a join public.organizations o on o.id=a.organization_id and o.slug='nexus-01') as maquinas,
  (select count(*) from public.wind_turbine_specs w join public.assets a on a.id=w.asset_id join public.organizations o on o.id=a.organization_id and o.slug='nexus-01') as specs,
  (select count(*) from public.wind_turbine_specs w join public.assets a on a.id=w.asset_id join public.organizations o on o.id=a.organization_id and o.slug='nexus-01' where w.wtgm is not null) as con_wtgm,
  (select count(*) from public.sites s join public.organizations o on o.id=s.organization_id and o.slug='nexus-01' where s.lat is not null or s.name = 'NEXUS') as con_coords_mas_nexus,
  (select count(*) from public.inspections) as inspecciones;
