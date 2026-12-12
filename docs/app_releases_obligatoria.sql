-- Correr en el SQL Editor de producción ANTES de publicar el release 4.0 con mandatory = true.
alter table public."app-releases" add column if not exists mandatory boolean not null default false;
