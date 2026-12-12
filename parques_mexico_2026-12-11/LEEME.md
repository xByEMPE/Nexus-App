# Catálogo eólico de México — exportación 2026-12-11

Fuente: la base Supabase de Blade Platform y el seed `supabase/seeds/wtgm_catalog.sql`.

| Archivo | Contenido | Filas |
|---|---|---|
| `parques.csv` | Parques eólicos: estado, municipio, coordenadas, fabricante, modelo, capacidad, años, estatus, desarrollador, esquema de mercado, propietario y clientes | 79 |
| `aerogeneradores.csv` | Aerogeneradores por parque, con su numeración (`numeracion`) y su posición dentro del parque (`orden`, orden natural) | 3 445 |
| `fabricantes.csv` / `modelos.csv` | Fabricantes y modelos de aerogenerador con sus datos técnicos | 8 / 41 |
| `empresas.csv` | Propietarios y clientes referenciados por los parques | 33 |
| `wtgm/wtgm_catalogo.csv` / `.json` | Catálogo WTGM: geometría por modelo (torre, rotor, pala, buje e incertidumbre) | 5 |
| `wtgm/*.wtgm` | Documento `.wtgm` de cada modelo, listo para usarse | 5 |
| `datos.json` | Todo lo anterior (excepto WTGM) en un solo JSON | — |
| `carga_postgres.sql` | Script de PostgreSQL: crea el esquema `catalogo_eolico` y carga todas las tablas, incluida WTGM. Se puede ejecutar varias veces sin duplicar filas | — |

**Notas para cargar los datos**
- Los CSV usan UTF-8 con BOM (se abren bien en Excel) y separador coma. Los `id` son UUID y relacionan los archivos entre sí: `aerogeneradores.parque_id` corresponde a `parques.id`.
- Las coordenadas son **del parque**, no de cada aerogenerador: ni la base actual ni los datos de Salvacon tienen coordenadas por aerogenerador.
- 26 parques comparten coordenadas con otro parque, por ejemplo las fases I y II de un mismo sitio.
- INGENIO (33 declarados) y VIENTOS DEL ALTIPLANO (50 declarados) no tienen aerogeneradores registrados.
- La numeración se conserva tal cual viene de la fuente (`WTG 12`, `A30`, `58`…); no sigue un formato único.
- Probado: `carga_postgres.sql` se cargó completo en un PostgreSQL 17 local y los conteos coinciden.
