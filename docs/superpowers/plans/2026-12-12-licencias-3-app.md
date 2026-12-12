# Licencias · Plan 3: puertas de licencia en la app — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que un piloto del cliente (`client_pilot`) solo pueda volar en Nexus App lo que su licencia permite: el método del paquete, una turbina nueva por permiso y el control remoto del lote. Debe funcionar sin señal, y reinstalar o borrar datos no debe regalar máquinas. Además, el número de licencia de cada piloto queda en el servidor (lo captura el portal) y la app cuenta y sube su tiempo de vuelo.

**Architecture:**
- **Servidor (NEXUS).** Una migración da a la app funciones `security definer` que devuelven solo lo que la app usa. A partir de ella el piloto ya no lee las tablas directamente.
- **App.** Un paquete nuevo, `mx.com.nexusio.fly.license`, con dos capas:
  - Un núcleo en Kotlin puro, probado con JUnit 4: lote firmado, verificación Ed25519 y bitácora/reglas.
  - Una capa Android delgada: almacén cifrado con Android Keystore, cliente HTTP de la Edge Function `license-lease`, serial del RC y fachada `Licensing`.
- **Pantallas.** `MainActivity` y las dos pantallas de vuelo llaman a la fachada en tres momentos: al lanzar el vuelo, al iniciar la primera misión de la turbina y al terminar al 100 %.

**Tech Stack:**
- Android: Kotlin 2.1, minSdk 24, `HttpURLConnection`, `org.json`, JUnit 4 (sin Robolectric ni mockk), DJI MSDK 5.20.1 (`KeyManager`) y BouncyCastle (API ligera Ed25519).
- Servidor: Supabase Postgres con pgTAP en el repo NEXUS.

**Spec:** `C:\Users\airsc\Documents\Nexus App\docs\superpowers\specs\2026-12-11-licencias-por-proyecto-design.md` (secciones «App de vuelo», «Quién vuela» y «Decisiones»). Es el plan 3 de 4: rol → servidor (en producción desde 2026-12-12) → **app** → portal.

## Global Constraints

**Repositorios y commits**
- Hay dos repos:
  - **NEXUS** (`C:\Users\airsc\Documents\NEXUS`): solo la Task 1. Va en la rama nueva `licencias-app-rpc`, creada desde `origin/main` en un worktree `.worktrees/licencias-app-rpc`. Antes, el PR `licencias-servidor` debe estar fusionado; si no lo está, la rama sale de `origin/licencias-servidor`.
  - **Nexus App** (`C:\Users\airsc\Documents\Nexus App`): Tasks 2–7. Va en la rama `licencias-app`, creada con `git switch -c licencias-app` **en la carpeta principal**, sin worktree. El árbol tiene cambios ajenos sin commit (`BackendConfig.kt`, `DroneCatalog.kt`, `DistanceSensing.kt`, `drone_catalog.json`, etc.) que el build necesita.
- Cada commit agrega **solo** los archivos de su tarea, con `git add <rutas>` y nunca `git add -A`/`.`. Ningún cambio ajeno entra a un commit.
- No hacer commit, push ni tocar producción sin autorización del usuario. Las migraciones de producción las pega el usuario en el SQL Editor.

**Contrato de la Edge Function** (plan 2, ya en producción)
- Petición: `POST {SUPABASE_URL}/functions/v1/license-lease` con `Authorization: Bearer <JWT>` y `apikey: <anon>`. Cuerpo: `{ project_id, rc_serial, install_id, label?, report? }`, con `report = { lease_id, events: [{ client_event_id, asset_id, type: "reserved"|"completed", method: "three_stop"|"one_stop", at, aircraft_serial }] }`.
- `200 { report, lease: { kid, payload, sig } }`. `payload` es el JSON en UTF-8 codificado en base64url sin relleno, y `sig` es Ed25519 sobre **esos bytes** decodificados.
- `409 { error, report }`: el reporte **sí se aplicó** y no llega lote.
- Otros errores llegan como `{ error }`:
  - 400: `input_invalid`, `report_invalid`
  - 401: `unauthorized`
  - 403: `forbidden_project`, `not_allowed`
  - 404: `license_missing`
  - 409 sin `report`: `license_inactive`, `controller_limit`, `controller_revoked`, `lease_not_found`
  - 503: `signing_unavailable`
- Campos del `payload`: `v, kid, lease_id, license_id, project_id, package, rc_serial, install_id, permits, machines_total, machines_held, machines_confirmed, available, held: [{asset_id, state}], issued_at`.
- Para el piloto, «máquinas usadas» es `machines_confirmed`. `machines_used` **no existe**.

**Reglas de la app**
- Paquetes: `a_three_stop` → solo `three_stop`; `a_one_stop` → solo `one_stop`; `b_integral` → los dos.
- Las puertas aplican **solo** a proyectos donde el usuario es `client_pilot`. A los técnicos internos no se les cambia nada y la app nunca llama a `license-lease` por ellos.
- Una vez enviado el reporte de un lote, la app **deja de gastar** ese lote en turbinas nuevas, haya llegado o no la respuesta. Solo adopta el lote que viene en una respuesta.
- Cada reporte lleva el `install_id` de la instalación que lo generó.
- `install_id` es un UUID aleatorio creado la primera vez. Desinstalar o borrar datos produce uno nuevo, y eso es intencional.
- El serial del RC sale de `RemoteControllerKey.KeySerialNumber` y el del dron de `FlightControllerKey.KeySerialNumber`; este último es solo para auditoría.
- La llave pública de firma la tiene el usuario (salida `LICENSE_PUBLIC_KEY` del keygen). Entra por `local.properties` → `BuildConfig.LICENSE_PUBLIC_KEY`, igual que `DJI_API_KEY`. Si falta o está vacía, ningún lote verifica y el `client_pilot` queda bloqueado, con mensaje.
- Umbral de recarga: con **≤ 1 permiso libre**, la siguiente sincronización con red reporta y recarga.
- Jornada típica: hasta **10 inspecciones por dron al día**. El tamaño de lote por defecto pasa de 5 a **10** (`licenses.lease_size default 10`, Task 1). Sigue siendo ajustable por licencia.
- Una turbina empezada y no terminada sigue reservada al día siguiente: terminarla no gasta otro permiso. Si se cancela, el admin libera la reserva desde el portal (plan 4).
- Tiempo de vuelo: cuenta de despegue a aterrizaje (`FlightControllerKey.KeyIsFlying`) mientras la app está en `FlightActivity` u `OneStopFlightActivity`. Aplica a **todos** los pilotos, no solo a `client_pilot`. Cada tramo es un registro con id propio, así que se sube sin duplicar aunque se reintente.
- No se reestilizan `FlightActivity` ni `OneStopFlightActivity`, que son pantallas de vuelo; solo se les agregan las puertas. En `MainActivity` se puede agregar un `TextView` de estado.
- Toda la copia de UI va en español. Los códigos del servidor no se muestran crudos al piloto.

## Review Focus

1. **Se pierde la red justo después de enviar un reporte.** El lote queda marcado como reportado: las turbinas ya tomadas se siguen volando y las nuevas piden sincronizar. Nunca se gastan dos veces (Task 3, `ledger_reportedLeaseBlocksNewTurbines`).
2. **Lote alterado, de otro control o de otra instalación** (APK o almacén manipulado). Se ignora y el piloto queda sin lote, no con más permisos (Task 3, pruebas del verificador y `adopt_rejectsForeignLease`).
3. **Se conecta otro RC a mitad de la jornada.** Las turbinas nuevas y las misiones se bloquean con un mensaje claro. Si el lote todavía no se ha reportado, la bitácora pendiente se reporta con el serial del lote (Tasks 3 y 4).
4. **Un piloto en dos proyectos.** Los lotes, bitácoras y permisos no se mezclan entre proyectos (Task 3, `ledgers_arePerProject`).
5. **Respuesta 409 con reporte** (licencia terminada o control revocado). La bitácora se da por aplicada, el lote se descarta y la UI explica por qué no se puede empezar una turbina nueva (Task 4, `parse409WithReport` y `sync_refusedClearsLeaseAndAcksJournal`).

---

## Archivos

| Archivo | Responsabilidad |
|---|---|
| NEXUS `supabase/migrations/20261213000100_app_flight_rpc.sql` (+ rollback) | RPCs de la app y salida del piloto de `can_read_project`/`can_read_org` |
| NEXUS `supabase/tests/21_app_flight_rpc.test.sql`, modify `17_client_pilot.test.sql` | pgTAP |
| `app/src/main/java/mx/com/nexusio/fly/ui/AppApi.kt` (+ test) | Llamadas a las RPCs y conversión de JSON |
| `.../license/SignedLease.kt`, `LeasePayload.kt`, `LeaseVerifier.kt` | Lote firmado: forma, decodificación y verificación |
| `.../license/LicenseLedger.kt` | Reglas puras: puede empezar, reservar, completar, armar reporte y adoptar respuesta |
| `.../license/LicenseStore.kt` | Estado persistido y cifrado (Keystore AES-GCM) e `install_id` |
| `.../license/LicenseClient.kt` | POST a `license-lease` y conversión de la respuesta |
| `.../license/RcSerial.kt` | Lectura de los seriales del RC y del dron por `KeyManager` |
| `.../license/Licensing.kt` | Fachada que usan las pantallas |
| Modify `MainActivity.kt`, `FlightActivity.kt`, `OneStopFlightActivity.kt`, `PilotConfigActivity.kt`, `onestop/job/RemoteWtgm.kt`, `ui/UpdateManager.kt`, `app/build.gradle` | Integración |
| `app/src/test/java/mx/com/nexusio/fly/license/*Test.kt`, `app/src/test/resources/license/test-vector.json` | Pruebas JVM |
| `docs/app_releases_obligatoria.sql` | Columna `mandatory` en `app-releases` (producción) |
| `.../drone/FlightTimer.kt`, `.../drone/FlightLogQueue.kt` (+ tests) | Tramos de vuelo y su cola de subida |

---

### Task 1: RPCs de la app, perfil y tiempo de vuelo del piloto (NEXUS)

**Files:**
- Create: `supabase/migrations/20261213000100_app_flight_rpc.sql`, `supabase/rollbacks/20261213000100_app_flight_rpc.down.sql`, `supabase/tests/21_app_flight_rpc.test.sql`
- Modify: `supabase/tests/17_client_pilot.test.sql`

**Interfaces:**
- Consumes: `private.is_admin()`, `private.is_assigned(p)`, `private.is_client_pilot_assigned(p)`, `private.can_fly_project(p)` (plan 2) y `public.licenses`.
- Produces: todas son `security definer set search_path = ''`, con revoke a `public, anon` y grant a `authenticated`.
  - `public.app_flight_projects() returns jsonb`: arreglo de proyectos donde `is_admin() or can_fly_project(id)`, con estado distinto de `archived` y ordenados por `created_at desc`. Cada elemento:
    ```json
    { "id", "name", "client": "<org name>", "wind_farm": "<nombres de sitios unidos con ', '>",
      "site_ids": [uuid], "is_client_pilot": bool,
      "license": { "package", "status" } | null }
    ```
    `is_client_pilot = is_client_pilot_assigned(id) and not (is_assigned(id) or is_admin())`. Es la misma forma que hoy produce `normalizarProyectos` más los dos campos nuevos.
  - `public.app_project_turbines(p_project uuid) returns jsonb`:
    ```json
    { "turbines": [{ "id", "name", "wind_turbine_specs": { "blade_length_m" } }],
      "inspections": [{ "asset_id", "status", "inspected_at", "blade_length_m" }] }
    ```
    Contiene los aerogeneradores de los sitios del proyecto, ordenados por nombre. Si no hay acceso, lanza `42501 'not_allowed'`.
  - `public.app_project_wtgm(p_project uuid) returns jsonb`: arreglo con la forma de `RemoteWtgm` (`id` = asset id, `wind_farm` = nombre del sitio, `manufacturer`, `wtg_model` = model, `tower_height_m` = hub_height_m, `rotor_diameter_m`, `blade_length_m`, `created_at` = null). Solo incluye turbinas del proyecto con `wtgm is not null`.
  - `public.app_turbine_wtgm(p_asset uuid) returns jsonb`: el `wtgm` de esa turbina, si el activo está en algún proyecto al que el usuario tiene acceso. Si no, `42501 'not_allowed'`.
  - `private.can_read_project` y `private.can_read_org` vuelven a la definición previa al plan 1, **sin** la rama de piloto. `is_client_pilot_assigned` y `assignments_select` no cambian.
  - `alter table public.licenses alter column lease_size set default 10;` (el rollback lo regresa a 5).
  - `public.pilot_profiles (user_id uuid primary key references public.profiles(id) on delete cascade, license_number text check (length(license_number) <= 64), updated_by uuid default auth.uid(), updated_at timestamptz not null default now())`. RLS: select al propio usuario o al admin; insert, update y delete solo admin. Lleva el trigger `set_updated_at`. El portal (plan 4) captura el número.
  - `public.pilot_flight_logs (id uuid primary key, user_id uuid not null references public.profiles(id) on delete cascade, seconds int not null check (seconds between 1 and 86400), started_at timestamptz not null, source text not null check (source in ('app','manual')), project_id uuid references public.projects(id) on delete set null, asset_id uuid references public.assets(id) on delete set null, aircraft_serial text check (length(aircraft_serial) <= 128), received_at timestamptz not null default now())`. RLS: select al propio usuario o al admin; ninguna escritura directa (todo por la RPC). Índice en `(user_id, started_at)`.
  - `public.app_my_pilot_profile() returns jsonb`: `{ "full_name", "license_number", "flight_seconds" }`, donde `flight_seconds` es la suma de los registros propios (0 si no hay).
  - `public.app_log_flight(p_entries jsonb) returns jsonb`: inserta registros del usuario actual con `on conflict (id) do nothing` y devuelve `{ "applied", "duplicates", "flight_seconds" }`. Cada entrada: `{ id, seconds, started_at, source, project_id?, asset_id?, aircraft_serial? }`. Errores `22023 'flight_log_invalid'`: más de 200 entradas, un tipo inválido, o un `project_id` en el que el usuario no puede volar (`is_admin() or can_fly_project`).

- [ ] **Step 1: Escribir las pruebas que fallan.**
  - **`21_app_flight_rpc.test.sql`**, con `tests.make_world()`, `pilot_a` (`client_pilot` de Org A asignado a Proyecto A) y una licencia `b_integral` en Proyecto A:
    - `pilot_a`: `jsonb_array_length(app_flight_projects()) = 1`; el elemento trae `id = project_a`, `client = 'Org A'`, `is_client_pilot = true` y `license->>'package' = 'b_integral'`.
    - `pilot_a`: `app_project_turbines(project_a)->'turbines'` tiene 1 elemento con `name = 'WTG-01'`. Sobre `project_b`: `throws_ok … '42501'`.
    - `pilot_a`: `select count(*)` en `projects`, `sites`, `assets`, `wind_turbine_specs`, `inspections`, `captures` y `organizations` da **0** en cada tabla.
    - `tech_a`: `app_flight_projects()` trae `project_a` con `is_client_pilot = false` y `license` incluida. `tech_a` sigue leyendo `projects` directamente (1 fila).
    - `mgr_a`: `app_flight_projects()` está vacío porque no vuela, y `mgr_a` sigue leyendo `projects` (1 fila).
    - `app_project_wtgm(project_a)`: 0 elementos. Tras `update wind_turbine_specs set wtgm = '{"a":1}'` como postgres, da 1 elemento con `id = asset_a`. `app_turbine_wtgm(asset_a) = '{"a":1}'`. Como `pilot_b` lanza `42501`.
    - `anon`: llamar `app_flight_projects()` lanza `42501`.
    - Una licencia nueva sin `lease_size` queda con 10.
    - `pilot_a`: `app_my_pilot_profile()` da `license_number = null` y `flight_seconds = 0`. Como admin, insertar `pilot_profiles(pilot_a, 'AFAC-123')` hace que `pilot_a` vea `license_number = 'AFAC-123'`. Un `update pilot_profiles` como `pilot_a` afecta 0 filas.
    - `pilot_a`: `app_log_flight` con dos entradas (600 s y 300 s) da `applied = 2` y `flight_seconds = 900`. Repetir la misma llamada da `applied = 0`, `duplicates = 2` y `flight_seconds = 900`.
    - `app_log_flight` con `project_id = project_b` como `pilot_a` lanza `22023`. Con `seconds = 0` también lanza `22023`.
    - `pilot_a` lee solo sus filas de `pilot_flight_logs`. `tech_a` lee 0 de las de `pilot_a`. El admin lee todas.
  - **`17_client_pilot.test.sql`**: las aserciones «`pilot_a` ve proyecto, sitio, activo, specs, inspección, organización y foto» pasan a esperar **0** filas, con descripción «… por tabla no; usa las RPC de la app». Las demás no cambian.
- [ ] **Step 2: Correr y ver que falla.** Run: `npx supabase db reset && npx supabase test db`. Expected: `21_app_flight_rpc` falla (`function public.app_flight_projects() does not exist`) y `17` falla en las aserciones cambiadas.
- [ ] **Step 3: Escribir la migración y el rollback.** El rollback restaura las definiciones de `can_read_project`/`can_read_org` de `20261211000200_client_pilot_access.sql` y borra las cuatro funciones.
- [ ] **Step 4: Correr y ver que pasa.** Run: `npx supabase db reset && npx supabase test db`. Expected: todos `ok`. Aplicar el rollback en local y volver a `db reset`.
- [ ] **Step 5: Commit** (solo con autorización): `git commit -m "App de vuelo: RPC exclusivas, perfil y tiempo de vuelo del piloto"`.

### Task 2: La app usa las RPCs (proyectos, turbinas, wtgm, perfil)

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/ui/AppApi.kt`, `app/src/test/java/mx/com/nexusio/fly/ui/AppApiTest.kt`
- Modify:
  - `MainActivity.kt`: `descargarProyectos` (~`:345-478`), `descargarTurbinasDelProyecto` (~`:480-530`) y la fuente de `jobDialog` (`:222-231`)
  - `onestop/job/RemoteWtgm.kt`
  - `PilotConfigActivity.kt`

**Interfaces:**
- Consumes: las cuatro RPCs de la Task 1. Para leer `profiles`, la RLS ya permite la fila propia.
- Produces:
  - `object AppApi` con funciones que hacen `POST {url}/rest/v1/rpc/<name>` usando `apikey` + `Authorization: Bearer`, todas bloqueantes y fuera del hilo principal:
    - `fun flightProjects(url: String, anonKey: String, token: String): JSONArray`
    - `fun projectTurbines(url: String, anonKey: String, token: String, projectId: String): JSONObject`
    - `fun projectWtgm(url: String, anonKey: String, token: String, projectId: String): JSONArray`
    - `fun turbineWtgm(url: String, anonKey: String, token: String, assetId: String): String`
    - `fun myPilotProfile(url: String, anonKey: String, token: String): JSONObject`
    - `fun logFlight(url: String, anonKey: String, token: String, entries: JSONArray): JSONObject`
  - Sin red lanzan `IOException`. Si el código HTTP no es 2xx lanzan `AppApiException(val status: Int)`.
  - El caché `cache_projects_<email>` guarda ahora los elementos de `app_flight_projects` tal cual, incluidos `is_client_pilot` y `license`.
  - `fun isClientPilot(project: JSONObject): Boolean = project.optBoolean("is_client_pilot", false)`. Un caché viejo sin el campo da `false`.

- [ ] **Step 1: Escribir las pruebas que fallan (`AppApiTest`).**
  - `isClientPilot` da `true` con `{"is_client_pilot":true}` y `false` con `{}`.
  - `turbinesFromRpc(json)` separa `turbines` e `inspections` en los dos `JSONArray` que hoy esperan los cachés `cache_master_turbines_<pid>`/`cache_inspected_turbines_<pid>`.
  - `RemoteWtgm.parseList` (ya existe en `RemoteWtgmTest`) acepta la salida de `app_project_wtgm` con `created_at: null`.
- [ ] **Step 2: Correr y ver que falla.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.ui.AppApiTest"`. Expected: FAIL (`AppApi` no existe).
- [ ] **Step 3: Implementar.**
  - `descargarProyectos` llama a `AppApi.flightProjects` y deja de normalizar: la RPC ya devuelve la forma normalizada.
  - `descargarTurbinasDelProyecto` hace una sola llamada a `AppApi.projectTurbines`.
  - `WtgmRemoteSource` recibe un `projectId: () -> String?`: `list()` usa `projectWtgm` y `download(id)` usa `turbineWtgm`. Sin proyecto, devuelve una lista vacía.
  - `PilotConfigActivity`: el nombre, el número de licencia y las horas salen de `AppApi.myPilotProfile` (`app_my_pilot_profile`, horas = `flight_seconds / 3600`; la Task 7 les suma lo pendiente en su cola). El número de licencia se muestra sin edición: se captura en el portal. Se quitan la lectura de `pilots` y el PATCH de `flight_hours` (`:208`, `:302`). Agregar horas a mano (`et_add_flight_hours`) se mantiene y crea un registro `source = 'manual'` en la cola de la Task 7. Esta tarea deja el botón con un `TODO(Task 7)` mínimo, sin perder lo capturado.
  - Reemplazar el token viejo de `PilotConfigActivity.kt:113` por `SessionManager.freshToken`.
- [ ] **Step 4: Verificar.**
  - Run: `gradlew.bat :app:testDebugUnitTest`. Expected: todo PASS, salvo `CaptureProfileTest.settingsAreAppliedInTheOriginalOrder`, que ya fallaba antes de este plan; anotarlo y no tocarlo.
  - Run: `gradlew.bat :app:assembleDebug`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** (solo con autorización), solo con los archivos de esta tarea: `git commit -m "App: proyectos, turbinas y wtgm por RPC; perfil desde profiles"`.

### Task 3: Núcleo de licencias (Kotlin puro)

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/license/SignedLease.kt`, `LeasePayload.kt`, `LeaseVerifier.kt` y `LicenseLedger.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/license/LeaseVerifierTest.kt` y `LicenseLedgerTest.kt`
- Copy: `NEXUS/supabase/functions/license-lease/test-vector.json` → `app/src/test/resources/license/test-vector.json`
- Modify: `app/build.gradle`
  - Agregar `implementation 'org.bouncycastle:bcprov-jdk18on:1.78.1'`. **Antes**, correr `gradlew.bat :app:dependencies --configuration debugRuntimeClasspath | findstr /i bouncycastle`. Si el SDK de DJI ya trae BouncyCastle, usar esa versión y no agregar otra.
  - Agregar `buildConfigField "String", "LICENSE_PUBLIC_KEY", "\"${localProps.getProperty('LICENSE_PUBLIC_KEY', '')}\""`, siguiendo el patrón de `DJI_API_KEY`.

**Interfaces:**
- Produces:
  - `data class SignedLease(val kid: String, val payload: String, val sig: String)`, con `fun toJson(): JSONObject` y `companion fun fromJson(o: JSONObject): SignedLease?`.
  - `data class LeasePayload(leaseId, licenseId, projectId, packageCode: String, rcSerial: String, installId: String, permits: Int, machinesTotal: Int, machinesHeld: Int, machinesConfirmed: Int, available: Int, held: Map<String, String> /* asset_id → state */, issuedAt: String)`.
    - `fun allows(method: String): Boolean`, según la tabla de paquetes de Global Constraints.
    - `companion fun parse(json: String): LeasePayload?`: `null` si falta un campo o el tipo está mal.
  - `object LeaseVerifier { fun verify(lease: SignedLease, publicKeyB64Url: String): LeasePayload? }`.
    - Decodifica base64url sin relleno y verifica con `Ed25519Signer` + `Ed25519PublicKeyParameters(raw, 0)` sobre los bytes decodificados del payload.
    - Nunca lanza excepción: llave inválida, base64 roto o JSON roto dan `null`.
  - `class LicenseLedger(val projectId: String, private val publicKey: String)`. Su estado es serializable a JSON con `fun toJson(): JSONObject` y `companion fun fromJson(o: JSONObject, projectId: String, publicKey: String): LicenseLedger`. Hay **un ledger por proyecto**.

    | Función | Comportamiento |
    |---|---|
    | `fun lease(): LeasePayload?` | Lote vigente, verificado |
    | `fun freePermits(): Int` | `permits` − turbinas reservadas localmente bajo este lote que no estaban en `held` |
    | `fun isHeld(assetId): Boolean` | La turbina está en `held` del lote o en las reservas locales |
    | `fun canStart(assetId, method, rcSerial: String?): StartDecision` | Ver reglas abajo |
    | `fun recordReserved(assetId, method, rcSerial, aircraftSerial, atIso, eventId): StartDecision` | Si `canStart` es `Allowed` y la turbina es nueva: agrega un evento `reserved` y la marca como reserva local. Si la turbina ya estaba tomada, no agrega evento. |
    | `fun recordCompleted(assetId, method, aircraftSerial, atIso, eventId)` | Agrega `completed` una sola vez por turbina y lote, salvo que `held` ya diga `completed`/`confirmed` |
    | `fun buildReport(): Report?` | `Report(leaseId, events)`: los eventos pendientes del lote más antiguo. Si es el lote vigente, lo marca **reportado**. Si no hay eventos pero hace falta recargar (`freePermits() <= 1`), devuelve un reporte con `events = []` del lote vigente. |
    | `fun adopt(lease: SignedLease, sentReport: Report?, installId, rcSerial): Boolean` | Verifica la firma y que `install_id`, `rc_serial` y `project_id` coincidan. Si no: `false` y no cambia nada. Si sí: quita de la bitácora los eventos de `sentReport`, reemplaza el lote y limpia la marca de reportado y las reservas locales ya enviadas. |
    | `fun acknowledgeRefused(sentReport: Report?)` | Quita los eventos enviados y descarta el lote, porque ya no se puede empezar nada nuevo |
    | `fun clearLease()` | Descarta el lote |

  - `sealed interface StartDecision`:
    - `object Allowed`
    - `data class Denied(val reason: DenyReason)`, con `enum class DenyReason { NO_LEASE, METHOD_NOT_IN_PACKAGE, RC_NOT_CONNECTED, WRONG_RC, NEEDS_SYNC, NO_PERMITS }`
  - Reglas de `canStart`, en este orden:
    1. Sin lote → `NO_LEASE`.
    2. Método fuera del paquete → `METHOD_NOT_IN_PACKAGE`.
    3. `rcSerial == null` → `RC_NOT_CONNECTED`.
    4. `rcSerial != lease.rcSerial` → `WRONG_RC`.
    5. `isHeld` → `Allowed`.
    6. Lote reportado → `NEEDS_SYNC`.
    7. `freePermits() > 0` → `Allowed`.
    8. Si no → `NO_PERMITS`.
  - Cada evento guarda el `lease_id` con el que se creó.

- [ ] **Step 1: Escribir las pruebas que fallan.**
  - **`LeaseVerifierTest`** (con `test-vector.json`):
    - El vector verifica y `packageCode == "a_one_stop"`.
    - Cambiar un carácter de `payload` o de `sig` da `null`.
    - Una llave de 31 bytes da `null`.
    - Un `sig` no base64url da `null` sin lanzar.
    - La llave vacía da `null`.
  - **`LicenseLedgerTest`**: construye lotes firmados en la prueba con un par Ed25519 de BouncyCastle (`Ed25519PrivateKeyParameters(SecureRandom())`).
    - `noLease_denies`: sin lote, `canStart` da `NO_LEASE`.
    - `methodOutsidePackage_denied`: con `a_three_stop`, `one_stop` da `METHOD_NOT_IN_PACKAGE`.
    - `wrongOrMissingRc_denied`: `null` da `RC_NOT_CONNECTED` y otro serial da `WRONG_RC`.
    - `newTurbine_consumesPermit`: con `permits = 2`, `recordReserved(T1)` deja `freePermits() == 1` y 1 evento. Repetir `T1` no agrega evento ni gasta.
    - `heldTurbine_alwaysAllowed`: con `held = {T9: reserved}` y `permits = 0`, `canStart(T9)` da `Allowed` y `recordReserved(T9)` no agrega evento.
    - `noPermits_denied`: con `permits = 1`, después de `T1` la turbina `T2` da `NO_PERMITS`.
    - `ledger_reportedLeaseBlocksNewTurbines`: tras `buildReport()`, `T2` (nueva) da `NEEDS_SYNC` y `T1` (reservada) sigue `Allowed`.
    - `adopt_acksSentEventsOnly`:
      - Se reporta `{e1}` y después se registra `completed(T1)` (`e2`). Al adoptar el lote nuevo queda solo `e2` en la bitácora.
      - `e2` conserva el `lease_id` del lote viejo, así que `buildReport()` siguiente lo manda con ese `lease_id`.
    - `adopt_rejectsForeignLease`:
      - Un lote con otra `install_id` da `false` y no cambia el estado.
      - Un lote con la firma de otra llave da `false`.
      - Un lote de otro `rc_serial` que el pedido da `false`.
    - `refused_acksAndClearsLease`: `acknowledgeRefused(report)` deja la bitácora vacía y `lease() == null`.
    - `reloadThreshold_buildsEmptyReport`: con 1 permiso libre y sin eventos, `buildReport()` da `Report(leaseId, [])`. Con 2 libres y sin eventos da `null`.
    - `ledger_roundTripsJson`: `fromJson(toJson())` conserva el lote, la bitácora, la marca de reportado y las reservas.
    - `ledgers_arePerProject`: dos ledgers de proyectos distintos no comparten permisos. Lo hace cumplir `Licensing` (Task 4) guardando un ledger por proyecto; esta prueba documenta que un ledger rechaza (`adopt == false`) un lote de otro `project_id`.
- [ ] **Step 2: Correr y ver que falla.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.license.*"`. Expected: FAIL (clases inexistentes).
- [ ] **Step 3: Implementar** las cuatro clases.
- [ ] **Step 4: Correr y ver que pasa.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.license.*"`. Expected: PASS.
- [ ] **Step 5: Commit** (solo con autorización): `git commit -m "Licencias: núcleo (lote firmado, verificación Ed25519 y bitácora)"`.

### Task 4: Almacén cifrado, cliente de `license-lease`, serial del RC y fachada

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/license/LicenseStore.kt`, `LicenseClient.kt`, `RcSerial.kt` y `Licensing.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/license/LicenseClientTest.kt` y `LicensingSyncTest.kt`

**Interfaces:**
- Consumes: `LicenseLedger`, `SignedLease`, `Report` y `StartDecision` (Task 3); `SessionManager.freshToken`; `BackendConfig`.
- Produces:
  - **Almacén**
    - `interface LicenseStorage { fun load(): JSONObject?; fun save(state: JSONObject) }`.
    - `class KeystoreLicenseStorage(ctx: Context) : LicenseStorage` usa AES-256-GCM con una llave del Android Keystore (alias `"nexus_license_v1"`) y guarda en `filesDir/license.bin` el IV y el cifrado.
      - Si el descifrado falla o la llave no existe, devuelve `null`: estado nuevo y `install_id` nuevo.
    - El estado es `{ "install_id": uuid, "ledgers": { "<projectId>": <LicenseLedger.toJson()> } }`.
  - **Cliente**
    - `sealed interface SyncResult`:
      - `data class Ok(val lease: SignedLease)`
      - `data class Refused(val code: String)`, que es el 409 con `report`
      - `data class Failed(val code: String, val status: Int)`
      - `object Offline`
    - `object LicenseClient`:
      - `fun parse(status: Int, body: String): SyncResult` es pura.
      - `fun post(url: String, anonKey: String, token: String, body: JSONObject): SyncResult` es bloqueante. Una `IOException` da `Offline`.
  - **Seriales**
    - `interface RcSerialSource { fun rcSerial(): String?; fun aircraftSerial(): String? }`.
    - `object DjiSerials : RcSerialSource` lee con `KeyManager.getInstance().getValue(KeyTools.createKey(RemoteControllerKey.KeySerialNumber))` y `FlightControllerKey.KeySerialNumber`. Devuelve `null` si no hay conexión o si el valor está vacío.
  - **Fachada**
    - `class Licensing(storage: LicenseStorage, publicKey: String, serials: RcSerialSource, send: (JSONObject) -> SyncResult, clock: () -> String)` es testable. `object LicensingProvider { fun get(ctx): Licensing }` arma la instancia real.
    - `fun sync(projectId: String): SyncOutcome` es bloqueante.
      - Hace un ciclo de hasta 5 llamadas mientras `buildReport()` dé algo o no haya lote. El `rc_serial` que se envía es el del RC conectado; si no hay RC, el del lote vigente; si no hay ninguno, no se llama.
      - Persiste el estado **antes** de enviar, para que la marca de reportado sobreviva.
      - `Ok` → `adopt`; si `adopt` da `false` (firma o datos ajenos), el resultado es `FAILED`, la bitácora no se borra y se detiene el ciclo. `Refused` → `acknowledgeRefused`. `Failed` de `license_missing`, `license_inactive`, `controller_revoked` o `forbidden_project` → `clearLease`. `Offline` u otro error → no cambia nada.
      - `enum class SyncOutcome { SYNCED, OFFLINE, NO_RC, REFUSED, FAILED }`.
    - `fun checkStart(projectId, assetId, method): StartDecision`.
    - `fun onMissionStart(projectId, assetId, method): StartDecision` llama a `recordReserved` con el RC y el dron actuales, y persiste.
    - `fun onTurbineCompleted(projectId, assetId, method)`.
    - `fun status(projectId): LicenseView?`, con `data class LicenseView(val packageCode: String, val machinesConfirmed: Int, val machinesTotal: Int, val freePermits: Int, val lastRefusal: String?)`.

- [ ] **Step 1: Escribir las pruebas que fallan.**
  - **`LicenseClientTest`**:
    - `parse(200, {report, lease:{kid,payload,sig}})` da `Ok`.
    - `parse409WithReport`: `parse(409, {"error":"license_inactive","report":{…}})` da `Refused("license_inactive")`.
    - `parse(409, {"error":"controller_limit"})` sin `report` da `Failed("controller_limit", 409)`.
    - `parse(500, "<html>")` da `Failed("internal_error", 500)`.
    - `parse(200, "{}")` da `Failed("lease_missing", 200)`.
  - **`LicensingSyncTest`**: usa `InMemoryStorage`, un `FakeSerials` y un `send` falso que registra los cuerpos y devuelve lotes firmados con una llave de prueba.
    - `sync_persistsReportedFlagBeforeSending`: si `send` lanza o da `Offline`, el estado guardado ya trae la marca de reportado.
    - `sync_sendsInstallIdAndRcFromConnectedRc`: el cuerpo lleva `install_id` del almacén y el `rc_serial` conectado.
    - `sync_noRc_usesLeaseRc_orSkips`: sin RC y con lote, se usa el serial del lote. Sin RC y sin lote, el resultado es `NO_RC` y no hay llamada.
    - `sync_refusedClearsLeaseAndAcksJournal`: `Refused` deja la bitácora vacía, `lease == null` y `status().lastRefusal == "license_inactive"`.
    - `installId_newWhenStorageEmpty`: con el almacén vacío se genera un UUID nuevo y se conserva entre llamadas.
- [ ] **Step 2: Correr y ver que falla.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.license.*"`. Expected: FAIL.
- [ ] **Step 3: Implementar.** `KeystoreLicenseStorage` y `DjiSerials` no tienen prueba JVM; se verifican en la Task 7.
- [ ] **Step 4: Correr y ver que pasa.** Run: `gradlew.bat :app:testDebugUnitTest && gradlew.bat :app:assembleDebug`. Expected: PASS y BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** (solo con autorización): `git commit -m "Licencias: almacén cifrado, cliente license-lease, serial del RC y fachada"`.

### Task 5: Puertas en `MainActivity`

**Files:**
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/MainActivity.kt` y su layout (un `TextView` de estado debajo del selector de proyecto)
- Create: `app/src/main/java/mx/com/nexusio/fly/license/LicenseMessages.kt` y `app/src/test/java/mx/com/nexusio/fly/license/LicenseMessagesTest.kt`

**Interfaces:**
- Consumes: `Licensing` y `LicenseView` (Task 4); `AppApi.isClientPilot` (Task 2).
- Produces:
  - Los extras `ASSET_ID` (String) y `METHOD` (`"three_stop"`/`"one_stop"`) en los intents de `FlightActivity` y `OneStopFlightActivity`. Se suman a los existentes; `PROJECT_ID` se agrega también al intent de `FlightActivity`.
  - `object LicenseMessages`:
    - `fun deny(reason: DenyReason): String` con estos textos exactos:
      - `NO_LEASE` → «Sin licencia activa en este control. Conéctate a internet con el control encendido.»
      - `METHOD_NOT_IN_PACKAGE` → «Tu paquete no incluye este método de inspección.»
      - `RC_NOT_CONNECTED` → «Conecta el control remoto para continuar.»
      - `WRONG_RC` → «Este control no es el registrado en la licencia.»
      - `NEEDS_SYNC` → «Conéctate a internet para empezar una turbina nueva.»
      - `NO_PERMITS` → «Sin turbinas disponibles en este control. Conéctate a internet para recargar.»
    - `fun refusal(code: String): String`:
      - `license_inactive` → «La licencia del proyecto está suspendida o terminada.»
      - `controller_revoked` → «Este control fue dado de baja de la licencia.»
      - `controller_limit` → «Se alcanzó el número de controles de la licencia.»
      - `license_missing` → «El proyecto no tiene licencia.»
      - Cualquier otro código → «No se pudo validar la licencia.»
    - `fun status(v: LicenseView, offline: Boolean): String` da «Licencia: {confirmadas}/{total} máquinas · {libres} turbinas disponibles en este control». Si `offline`, agrega « · sin conexión».

- [ ] **Step 1: Escribir la prueba que falla.** `LicenseMessagesTest` cubre cada `DenyReason`, cada código de rechazo, uno desconocido y el texto de estado con y sin «sin conexión».
- [ ] **Step 2: Correr y ver que falla.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.license.LicenseMessagesTest"`. Expected: FAIL.
- [ ] **Step 3: Implementar en `MainActivity`.** Solo para proyectos con `is_client_pilot = true`; para los demás, todo sigue igual.
  - **Sincronizar.** Al elegir proyecto (`spinnerProject`, `:423`) y en `onResume` correr `Licensing.sync(projectId)` en un hilo. Después actualizar el `TextView` de estado.
  - **Métodos.** Deshabilitar `rb_three_stop`/`rb_single_stop` según `status().packageCode`. Si solo uno está permitido, dejarlo marcado.
  - **Antes de `flightLauncher.launch` (`:821`).** Llamar `checkStart(projectId, assetId, method)`. Si da `Denied`, mostrar un `AlertDialog` con `LicenseMessages.deny(...)` y no lanzar. `assetId` sale de `cache_master_turbines_<pid>` buscando por el nombre de la turbina elegida; si no se encuentra, también se bloquea con «No se encontró la turbina en el proyecto.».
  - **Al terminar al 100 %.** En CASO 1 (`:155`) y en CASO 2 cuando `completadas.size >= 3` (`:178`), llamar `onTurbineCompleted(projectId, assetId, method)` y después `sync` si hay red.
- [ ] **Step 4: Verificar.** Run: `gradlew.bat :app:testDebugUnitTest && gradlew.bat :app:assembleDebug`. Expected: PASS y BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** (solo con autorización): `git commit -m "Licencias: puertas y estado en MainActivity"`.

### Task 6: Puertas en las pantallas de vuelo

**Files:**
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/FlightActivity.kt`, en el caso `BRIGHTNESS` antes de `iniciarSecuenciaDeFotos()` (~`:427`), y `app/src/main/java/mx/com/nexusio/fly/drone/onestop/OneStopFlightActivity.kt`, en `iniciarMision()` antes de `gateway.upload` (~`:921`)

**Interfaces:**
- Consumes: `Licensing.onMissionStart` (Task 4); los extras `PROJECT_ID`, `ASSET_ID` y `METHOD` (Task 5); `LicenseMessages.deny` (Task 5).

- [ ] **Step 1: Implementar.** La puerta solo corre si el intent trae `ASSET_ID`, y `MainActivity` solo lo manda para `client_pilot`; para los técnicos no hay cambio. En las dos pantallas:
  - Llamar `onMissionStart(projectId, assetId, method)`.
  - Si da `Denied`, no iniciar la misión: mostrar el mensaje con el mismo tipo de diálogo que la pantalla ya usa para «Motores Apagados» y dejar el estado como estaba, sin cambios visuales nuevos.
  - Es idempotente: en Three-stop corre en cada pala, pero solo la primera reserva gasta permiso.
- [ ] **Step 2: Verificar.** Run: `gradlew.bat :app:testDebugUnitTest && gradlew.bat :app:assembleDebug`. Expected: PASS y BUILD SUCCESSFUL. La prueba real es en campo (Task 7).
- [ ] **Step 3: Commit** (solo con autorización): `git commit -m "Licencias: reserva de turbina y control del lote al iniciar la misión"`.

### Task 7: Tiempo de vuelo automático

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/FlightTimer.kt`, `FlightLogQueue.kt`; tests `app/src/test/java/mx/com/nexusio/fly/drone/FlightTimerTest.kt`, `FlightLogQueueTest.kt`
- Modify: `FlightActivity.kt` y `OneStopFlightActivity.kt` (listener de `KeyIsFlying`, sin cambios visuales), `MainActivity.kt` (subir la cola en `onResume`), `PilotConfigActivity.kt` (horas manuales a la cola)

**Interfaces:**
- Consumes: `AppApi.logFlight` y `AppApi.myPilotProfile` (Task 2).
- Produces:
  - `class FlightTimer(private val now: () -> Long)`: `fun onFlying(isFlying: Boolean): FlightSegment?`. Al pasar de `false` a `true` guarda el inicio. Al pasar de `true` a `false` devuelve `FlightSegment(startedAtMs, seconds)`. Un valor repetido no cambia nada. Los tramos de menos de 1 s se descartan.
  - `fun close(): FlightSegment?`: cierra un tramo abierto. Se llama en `onDestroy` si la pantalla se cierra en el aire.
  - `class FlightLogQueue(storage: KeyValue)`, con `interface KeyValue { fun get(): String?; fun put(v: String) }`, guardada en `Nexus_Safety_Prefs` bajo `flight_log_queue`.
    - `fun add(seconds: Int, startedAtIso: String, source: String, projectId: String?, assetId: String?, aircraftSerial: String?): String` devuelve el UUID nuevo del registro.
    - `fun pending(): JSONArray`, a lo más 200 entradas.
    - `fun ack(ids: Set<String>)`.
    - `fun pendingSeconds(): Int`.

- [ ] **Step 1: Escribir las pruebas que fallan.**
  - `FlightTimerTest`:
    - Despegue en t=0 y aterrizaje en t=600 000 ms dan `seconds = 600`.
    - Un `true` repetido no reinicia el inicio.
    - Un aterrizaje sin despegue previo da `null`.
    - `close()` con un tramo abierto devuelve lo acumulado.
    - Un tramo de 500 ms se descarta.
  - `FlightLogQueueTest`:
    - `add` dos veces da 2 pendientes con ids distintos.
    - `ack` de uno deja 1.
    - `pendingSeconds` suma.
    - El contenido sobrevive al recrear la cola con el mismo `KeyValue`.
- [ ] **Step 2: Correr y ver que falla.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.drone.FlightTimerTest" --tests "mx.com.nexusio.fly.drone.FlightLogQueueTest"`. Expected: FAIL.
- [ ] **Step 3: Implementar.**
  - En las dos pantallas de vuelo: un `FlightTimer` alimentado por `KeyManager.listen(KeyTools.createKey(FlightControllerKey.KeyIsFlying), this)`. Cada tramo cerrado va a la cola con `source = 'app'`, `PROJECT_ID`, `ASSET_ID` si viene y el serial del dron (`DjiSerials.aircraftSerial()`).
  - En `MainActivity.onResume` y en `PilotConfigActivity`: si hay red y pendientes, `AppApi.logFlight(pending)` y luego `ack` de todos los enviados. `applied` y `duplicates` cuentan igual como recibidos.
  - Las horas manuales de `PilotConfigActivity` entran a la cola con `source = 'manual'`, en segundos.
- [ ] **Step 4: Verificar.** Run: `gradlew.bat :app:testDebugUnitTest && gradlew.bat :app:assembleDebug`. Expected: PASS y BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** (solo con autorización): `git commit -m "Tiempo de vuelo automático y sincronizado con el servidor"`.

### Task 8: Versión obligatoria, versión 4.0 y prueba en el control

**Files:**
- Create: `docs/app_releases_obligatoria.sql`, `app/src/test/java/mx/com/nexusio/fly/ui/UpdateManagerTest.kt`
- Modify: `app/src/main/java/mx/com/nexusio/fly/ui/UpdateManager.kt`, `app/build.gradle` (`versionCode 4`, `versionName '4.0'`)

**Interfaces:**
- Produces: `fun requiresMandatoryUpdate(currentCode: Int, releases: JSONArray): Boolean` en `UpdateManager`, como función pura en su `companion`. Es `true` si algún release tiene `version_code > currentCode` y `mandatory = true`.

- [ ] **Step 1: Escribir la prueba que falla** (`UpdateManagerTest`):
  - `[{v:5, mandatory:false}]` con current 4 da `false`.
  - `[{v:5, mandatory:true}]` con current 4 da `true`.
  - `[{v:4, mandatory:true}]` con current 4 da `false`.
  - Sin el campo `mandatory` da `false`.
- [ ] **Step 2: Correr y ver que falla.** Run: `gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.ui.UpdateManagerTest"`. Expected: FAIL.
- [ ] **Step 3: Implementar.**
  - `checkForUpdates` pide `select=version_code,mandatory,apk_url,version_name&order=version_code.desc`. Si `requiresMandatoryUpdate`, el diálogo de actualización no se puede cancelar: sin botón cancelar y `setCancelable(false)`.
  - `docs/app_releases_obligatoria.sql`: `alter table public."app-releases" add column if not exists mandatory boolean not null default false;`.
- [ ] **Step 4: Verificar.** Run: `gradlew.bat :app:testDebugUnitTest && gradlew.bat :app:assembleDebug`. Expected: PASS y BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** (solo con autorización): `git commit -m "App 4.0: actualización obligatoria"`.
- [ ] **Step 6: Producción.** Cada paso lo hace el usuario o se hace con su autorización explícita.
  1. Pegar `NEXUS 20261213000100_app_flight_rpc.sql` en el SQL Editor. A partir de aquí, la app 3.0 de un `client_pilot` deja de ver proyectos (esto es intencional). Los técnicos siguen igual.
  2. Pegar `docs/app_releases_obligatoria.sql`.
  3. Poner `LICENSE_PUBLIC_KEY=<llave pública>` en `local.properties` y compilar el APK release 4.0.
  4. Publicarlo en `app-releases` con `mandatory = true`.
- [ ] **Step 7: Prueba en el control (checklist manual).** Con una licencia de prueba (`a_one_stop`, 2 máquinas, `lease_size = 2`) y un `client_pilot` asignado:
  1. Con red, al elegir el proyecto aparece «Licencia: 0/2 máquinas · 2 turbinas disponibles» y solo One Stop queda habilitado.
  2. Sin red, iniciar la misión en T1 baja a 1 disponible. Repetir en T1 no baja.
  3. Con 0 libres, T3 muestra «Sin turbinas disponibles…». T1 se puede terminar.
  4. Con otro RC conectado aparece «Este control no es el registrado…».
  5. Con red, al terminar T1 la licencia queda en 1/2 confirmadas (paquete A).
  6. Al borrar datos de la app y volver a entrar, se crea otra instalación y el lote anterior aparece perdido en la base: `select status from license_leases`.
  7. Con un técnico no aparece estado de licencia y vuela igual que antes.
  8. Un vuelo de unos 5 minutos suma unos 5 minutos en «Perfil de piloto» y en `select sum(seconds) from pilot_flight_logs where user_id = …`. Si se repite la sincronización, no se duplica.
  9. El número de licencia capturado por el admin (por ahora en el SQL Editor: `insert into pilot_profiles …`) aparece en «Perfil de piloto».
