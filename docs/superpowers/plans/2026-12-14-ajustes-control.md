# Ajustes del control — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ajustes lee y escribe de verdad en el dron (límites, RTH, pérdida de señal, evasión, batería, origen) en una pantalla por secciones. Las misiones fijan sus propias reglas y las restauran solo con el dron en tierra.

**Architecture:**
- La lógica pura (validación, límites de misión, restauración pendiente, controlador de la pantalla) va en clases sin Android ni DJI, probadas con JUnit.
- El acceso a DJI va detrás de puertos con interfaz, como `ReturnHomePort` y `ObstacleAvoidancePort`.
- Los valores previos que cambia una misión se guardan en el teléfono (`PendingDroneRestore`). Así se pueden restaurar al aterrizar aunque la pantalla de misión ya no exista.

**Tech Stack:** Kotlin, Android Views (XML), DJI MSDK 5.20.1 (`KeyManager`, `FlightControllerKey`, `RemoteControllerKey`, `PerceptionManager`), coroutines, JUnit 4 + org.json (como `license/`).

**Spec:** `docs/superpowers/specs/2026-12-14-ajustes-control-design.md`

## Global Constraints

- Trabajo en el worktree `C:\Users\airsc\Documents\Nexus App\.worktrees\ajustes-control`, rama `ajustes-control`, creada desde `main`. Los cambios sin commit de `main` (arreglo de licencias, «Sin fecha») no se tocan.
- MSDK 5.20.1, sin actualizarlo. Claves verificadas en el jar:
  - `KeyHeightLimit`, `KeyHeightLimitRange`, `KeyDistanceLimit`, `KeyDistanceLimitEnabled`, `KeyDistanceLimitRange`, `KeyGoHomeHeight`, `KeyGoHomeHeightRange`, `KeyFailsafeAction` (GOHOME/HOVER/LANDING), `KeyLowBatteryWarningThreshold`, `KeySeriousLowBatteryWarningThreshold`, `KeyIsFlying`, `KeyAltitude` (todas de `FlightControllerKey`);
  - `RemoteControllerKey.KeyRcGPSInfo`;
  - `ObstacleAvoidanceType` BRAKE/BYPASS/CLOSE.

  Un ajuste que el dron conectado no responde se muestra «No disponible en este dron».
- No se reestilizan `FlightActivity` ni `OneStopFlightActivity`: solo se agrega comportamiento. `AircraftSettingsActivity` sí se rediseña.
- Textos en español; paleta y estilos `nx_` existentes (`res/values/colors.xml`, `item_nx_*`).
- Nada se escribe en el dron al abrir Ajustes, salvo aplicar una restauración pendiente con el dron en tierra.
- Las restauraciones de misión solo se aplican con `KeyIsFlying = false`, y al mismo dron (serial `FlightControllerKey.KeySerialNumber`) que las generó.
- Valores fijos del spec:
  - aviso al subir la altura máxima sobre 120 m: «Volar sobre 120 m requiere permiso de la autoridad. ¿Continuar?»;
  - margen de subida del límite en misión: 10 m;
  - Three Stop: horizontal freno 2.5 m / aviso 16 m; arriba y abajo freno 3 m / aviso 10 m; failsafe HOVER;
  - One Stop (sin cambios): BRAKE 3 m; aviso 16 m horizontal y 10 m arriba/abajo; failsafe GOHOME.
- Pruebas: `./gradlew.bat :app:testDebugUnitTest` (desde la raíz del worktree). No se genera APK en este trabajo: el usuario compila al terminar todo. Para verificar que compila basta `./gradlew.bat :app:compileDebugKotlin`.

## Review Focus

1. **El dron se desconecta a media escritura o lectura:** el campo muestra el error y no «Guardado ✓». Lo prueba `controller_writeFailsWhenPortThrows` (Task 4).
2. **La app muere en vuelo con una restauración pendiente:** al volver a abrir la app con el dron en tierra se aplica. Lo prueban `restorer_appliesPendingWhenLanded_afterReload` (Task 2) y Task 6 lo conecta a `MainActivity`.
3. **Se cambia de dron con una restauración pendiente del anterior:** no se aplica al dron nuevo y se conserva. Lo prueba `restorer_skipsOtherAircraft` (Task 2).
4. **La lectura de vuelta devuelve otro valor que el escrito** (el dron lo recortó): se muestra el leído con aviso. Lo prueba `controller_readBackDiffers_showsDroneValue` (Task 4).
5. **El piloto baja la altura máxima por debajo de la RTH actual:** se avisa y no se envía. Lo prueba `rules_heightBelowRth_rejected` (Task 1).

---

### Task 1: Reglas de ajustes y límites de misión (lógica pura)

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/SettingsRules.kt`
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/MissionLimits.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/settings/SettingsRulesTest.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/settings/MissionLimitsTest.kt`

**Interfaces:**
- Produces:
  - `sealed interface Check { object Ok; object NeedsPermitConfirm; data class Rejected(val reason: String) }`
  - `object SettingsRules`:
    - `fun heightLimit(value: Int, range: IntRange?, currentRth: Int?): Check`
    - `fun rthHeight(value: Int, range: IntRange?, heightLimit: Int?): Check`
    - `fun distanceLimit(value: Int, range: IntRange?): Check`
    - `fun batteryThresholds(low: Int, serious: Int): Check`
    - `fun avoidanceDistance(value: Double, range: ClosedFloatingPointRange<Double>?): Check`
    - `const val PERMIT_HEIGHT_M = 120`
  - `sealed interface LimitDecision { object Enough; data class Raise(val toM: Int); data class OutOfRange(val neededM: Int, val maxM: Int) }`
  - `object MissionLimits`:
    - `fun decide(neededM: Int, currentM: Int?, range: IntRange?): LimitDecision`
    - `fun maxHorizontalDistanceM(points: List<Vec3>, home: Vec3): Int`
    - `const val MARGIN_M = 10`

  `Vec3` es `mx.com.nexusio.fly.drone.onestop.flightcore.Vec3`.

- [ ] **Step 1: Crear el worktree**

Run: `git -C "C:/Users/airsc/Documents/Nexus App" worktree add .worktrees/ajustes-control -b ajustes-control main`
Expected: worktree creado. `.worktrees/` ya está en `.gitignore`; si no, agregarlo en este commit.

- [ ] **Step 2: Escribir las pruebas que fallan**

```kotlin
// SettingsRulesTest
@Test fun rules_heightWithinRange_ok() = assertEquals(Check.Ok, SettingsRules.heightLimit(100, 20..500, currentRth = 60))
@Test fun rules_heightAbovePermit_needsConfirm() = assertEquals(Check.NeedsPermitConfirm, SettingsRules.heightLimit(250, 20..500, currentRth = 60))
@Test fun rules_heightOutOfRange_rejected() = assertTrue(SettingsRules.heightLimit(600, 20..500, 60) is Check.Rejected)
@Test fun rules_heightBelowRth_rejected() = assertTrue(SettingsRules.heightLimit(50, 20..500, currentRth = 60) is Check.Rejected)
@Test fun rules_rthAboveHeightLimit_rejected() = assertTrue(SettingsRules.rthHeight(220, 20..500, heightLimit = 200) is Check.Rejected)
@Test fun rules_rthWithinLimit_ok() = assertEquals(Check.Ok, SettingsRules.rthHeight(150, 20..500, heightLimit = 200))
@Test fun rules_unknownRange_onlyRelationalChecks() = assertEquals(Check.NeedsPermitConfirm, SettingsRules.heightLimit(300, null, null))
@Test fun rules_seriousNotBelowLow_rejected() = assertTrue(SettingsRules.batteryThresholds(low = 20, serious = 20) is Check.Rejected)
@Test fun rules_avoidanceOutOfRange_rejected() = assertTrue(SettingsRules.avoidanceDistance(0.5, 1.0..10.0) is Check.Rejected)

// MissionLimitsTest
@Test fun limits_enough() = assertEquals(LimitDecision.Enough, MissionLimits.decide(neededM = 190, currentM = 200, range = 20..500))
@Test fun limits_raisesWithMargin() = assertEquals(LimitDecision.Raise(240), MissionLimits.decide(230, 200, 20..500))
@Test fun limits_raiseCappedAtRangeMax() = assertEquals(LimitDecision.Raise(500), MissionLimits.decide(495, 200, 20..500))
@Test fun limits_outOfRange() = assertEquals(LimitDecision.OutOfRange(520, 500), MissionLimits.decide(520, 200, 20..500))
@Test fun limits_unknownCurrent_raises() = assertEquals(LimitDecision.Raise(240), MissionLimits.decide(230, null, 20..500))
@Test fun limits_maxHorizontalDistance() = assertEquals(50, MissionLimits.maxHorizontalDistanceM(listOf(Vec3(30.0, 40.0, 100.0), Vec3(-10.0, 0.0, 5.0)), Vec3(0.0, 0.0, 0.0)))
@Test fun limits_maxHorizontalDistance_roundsUp() = assertEquals(11, MissionLimits.maxHorizontalDistanceM(listOf(Vec3(10.2, 0.0, 0.0)), Vec3(0.0, 0.0, 0.0)))
@Test fun limits_maxHorizontalDistance_empty() = assertEquals(0, MissionLimits.maxHorizontalDistanceM(emptyList(), Vec3(0.0, 0.0, 0.0)))
```

- [ ] **Step 3: Implementar `SettingsRules` y `MissionLimits`**

Reglas:
- `heightLimit`:
  1. Fuera de `range` → `Rejected("Fuera del rango del dron: a–b m")`.
  2. Si no, `value < currentRth` → `Rejected("La altura máxima no puede quedar por debajo de la altura de regreso (N m)")`.
  3. Si no, `value > PERMIT_HEIGHT_M` → `NeedsPermitConfirm`.
  4. Si no, `Ok`.
- `rthHeight`: rango, y luego `value > heightLimit` → `Rejected("La altura de regreso no puede pasar la altura máxima (N m)")`.
- `batteryThresholds`: `serious < low`; si no, `Rejected("El nivel crítico debe ser menor que el de aviso")`.
- `MissionLimits.decide`:
  - si `currentM != null && currentM >= neededM` → `Enough`;
  - si no, `to = neededM + MARGIN_M`;
  - si `range != null && neededM > range.last` → `OutOfRange(neededM, range.last)`;
  - si no, `Raise(min(to, range?.last ?: to))`.
- `maxHorizontalDistanceM`: `ceil` del máximo de `hypot(p.x - home.x, p.y - home.y)`; 0 si la lista está vacía.

- [ ] **Step 4: Correr las pruebas**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "mx.com.nexusio.fly.drone.settings.*"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/mx/com/nexusio/fly/drone/settings app/src/test/java/mx/com/nexusio/fly/drone/settings
git commit -m "Ajustes: reglas de validación y límites de misión"
```

---

### Task 2: Restauración pendiente guardada en el teléfono

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/PendingDroneRestore.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/settings/PendingDroneRestoreTest.kt`

**Interfaces:**
- Produces:
  - `sealed interface SavedValue { data class IntV(val v: Int); data class DoubleV(val v: Double); data class BoolV(val v: Boolean); data class EnumV(val name: String) }`
  - `interface RestoreStorage { fun load(): String?; fun save(json: String) }`. Producción: `SharedPreferences` `Nexus_Drone_Restore`, clave `pending`.
  - `class PendingDroneRestore(storage: RestoreStorage)`:
    - `fun recordIfFirst(aircraftSerial: String, settingId: String, previous: SavedValue)`: guarda solo la primera vez por `settingId` desde la última restauración, y conserva el orden;
    - `fun pending(): Pending?`, con `data class Pending(val aircraftSerial: String, val entries: List<Pair<String, SavedValue>>)`;
    - `fun remove(settingIds: Collection<String>)`;
    - `fun isEmpty(): Boolean`.
  - `interface DroneRestorePort { suspend fun aircraftSerial(): String?; suspend fun isFlying(): Boolean?; suspend fun write(settingId: String, value: SavedValue) }`
  - `class DroneRestorer(store: PendingDroneRestore, port: DroneRestorePort)`:
    - `suspend fun restoreIfLanded(): RestoreOutcome`, con `enum class RestoreOutcome { NOTHING, APPLIED, PARTIAL, IN_FLIGHT, OTHER_AIRCRAFT, NO_DRONE }`;
    - aplica en orden inverso; quita del store lo aplicado y deja lo que falló.
  - IDs de ajuste (constantes en `object SettingIds`):
    - `FAILSAFE`, `RTH_HEIGHT`, `RTH_PATH`, `HEIGHT_LIMIT`, `DISTANCE_LIMIT`, `DISTANCE_LIMIT_ENABLED`, `AVOID_TYPE`;
    - por dirección `UP`/`DOWN`/`HORIZONTAL`: `fun avoidEnabled(dir)`, `fun avoidBraking(dir)`, `fun avoidWarning(dir)`, con el formato `"avoid.<dir>.enabled|braking|warning"`.

- [ ] **Step 1: Escribir las pruebas que fallan**

Nombres y asserts:
- `store_recordsOnlyFirstPreviousPerSetting`: dos `recordIfFirst` de `FAILSAFE` (HOVER y luego GOHOME) dejan `EnumV("HOVER")`.
- `store_survivesReload`: nueva `PendingDroneRestore` sobre el mismo storage ve las mismas entradas y el mismo serial.
- `restorer_inFlight_doesNothing`: `isFlying = true` → `IN_FLIGHT`, sin escrituras, entradas intactas.
- `restorer_appliesPendingWhenLanded_afterReload`: grabar, recrear store y restorer, `isFlying = false` → `APPLIED`; escrituras en orden inverso; store vacío.
- `restorer_skipsOtherAircraft`: serial distinto → `OTHER_AIRCRAFT`, sin escrituras, entradas intactas.
- `restorer_partialFailureKeepsFailed`: el puerto lanza en `HEIGHT_LIMIT` → `PARTIAL`; queda solo `HEIGHT_LIMIT`.
- `restorer_unknownFlyingState_doesNothing`: `isFlying = null` → `NO_DRONE`.
- `store_corruptJson_startsEmpty`: storage con `"{"` → `isEmpty()`.

- [ ] **Step 2: Correr y ver que fallan**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*PendingDroneRestoreTest"`
Expected: FAIL (clases no existen)

- [ ] **Step 3: Implementar**

JSON con `org.json`: `{ "serial": "...", "entries": [ { "id": "...", "t": "i|d|b|e", "v": ... } ] }`. `recordIfFirst` con otro serial mientras hay entradas pendientes de otro dron no mezcla: deja las del primero y no graba (log). Nunca lanza al cargar.

- [ ] **Step 4: Correr las pruebas**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*PendingDroneRestoreTest"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/mx/com/nexusio/fly/drone/settings/PendingDroneRestore.kt app/src/test/java/mx/com/nexusio/fly/drone/settings/PendingDroneRestoreTest.kt
git commit -m "Ajustes: restauración pendiente de misión guardada y aplicada en tierra"
```

---

### Task 3: Puertos DJI de misión graban en la restauración pendiente

**Files:**
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/onestop/ReturnHomeSetup.kt` (`ReturnHomePort`, `DjiReturnHomePort`)
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/onestop/ObstacleAvoidanceSetup.kt` (`DjiObstacleAvoidancePort`)
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/DjiDroneRestorePort.kt`
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/DroneRestoreProvider.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/onestop/ReturnHomeSetupTest.kt` (fakes actualizados si cambia la interfaz)

**Interfaces:**
- Consumes: `PendingDroneRestore`, `SavedValue`, `SettingIds`, `DroneRestorePort`, `DroneRestorer` (Task 2).
- Produces:
  - `ReturnHomePort` agrega:
    - `suspend fun setFailsafe(action: String)`, con `"GOHOME"|"HOVER"|"LANDING"`; `setFailsafeGoHome()` queda como `setFailsafe("GOHOME")`;
    - `suspend fun heightLimit(): Int?`, `suspend fun heightLimitRange(): IntRange?`, `suspend fun setHeightLimit(m: Int)`;
    - `suspend fun distanceLimit(): Pair<Boolean, Int>?`, `suspend fun distanceLimitRange(): IntRange?`, `suspend fun setDistanceLimit(m: Int)`.

    Todos tienen implementación por defecto que lanza `UnsupportedOperationException`, para no romper los fakes existentes.
  - `DjiReturnHomePort(store: PendingDroneRestore)` y `DjiObstacleAvoidancePort(store: PendingDroneRestore)`: antes de cada escritura leen el valor previo y llaman `store.recordIfFirst(serial, id, previous)`, en lugar de `RestoreJournal`. `restorePrevious()` se elimina de ambos; las llamadas se reemplazan en Task 5 y 6.
  - `object DroneRestoreProvider { fun store(ctx): PendingDroneRestore; fun restorer(ctx): DroneRestorer }` (instancia única, `applicationContext`).
  - `DjiDroneRestorePort`: implementa `write` por `settingId`, con las mismas claves y llamadas `PerceptionManager` que usan los puertos. Implementa `isFlying` con `KeyIsFlying` y `aircraftSerial` con `FlightControllerKey.KeySerialNumber`.

- [ ] **Step 1: Ajustar los fakes de `ReturnHomeSetupTest` y `ObstacleAvoidanceSetupTest` si dejan de compilar**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*ReturnHomeSetupTest" --tests "*ObstacleAvoidanceSetupTest"`
Expected: PASS antes y después del cambio (comportamiento de setup sin cambios).

- [ ] **Step 2: Implementar los cambios de interfaz y los puertos DJI**

El serial del dron se lee una vez por puerto (`KeySerialNumber`). Si es `null`, se graba con `""` y `DroneRestorer` lo trata como `OTHER_AIRCRAFT` frente a cualquier serial real. Los valores de `PerceptionManager` (Double/Boolean/enum) se mapean a `SavedValue`.

- [ ] **Step 3: Verificar compilación y pruebas**

Run: `./gradlew.bat :app:compileDebugKotlin` y luego `./gradlew.bat :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL. `OneStopFlightActivity.restaurarDron` deja de compilar por `restorePrevious`: en este paso solo se elimina esa llamada para los dos puertos (la cámara sigue igual) y se agrega `// Task 6`. Task 6 conecta el restaurador.

- [ ] **Step 4: Commit**

```bash
git add -A app/src/main/java/mx/com/nexusio/fly/drone app/src/test/java/mx/com/nexusio/fly/drone
git commit -m "Misiones: los ajustes que cambian se guardan para restaurarlos en tierra"
```

---

### Task 4: Controlador de la pantalla de Ajustes (lectura, escritura, confirmación)

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/DroneSettingsPort.kt`
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/DroneSettingsController.kt`
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/settings/DjiDroneSettingsPort.kt`
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/settings/DroneSettingsControllerTest.kt`

**Interfaces:**
- Consumes: `SettingsRules`, `Check` (Task 1).
- Produces:
  - `enum class Field { HEIGHT_LIMIT, DISTANCE_LIMIT_ENABLED, DISTANCE_LIMIT, RTH_HEIGHT, FAILSAFE, AVOID_TYPE, AVOID_H_BRAKE, AVOID_H_WARN, AVOID_UP_BRAKE, AVOID_UP_WARN, AVOID_DOWN_BRAKE, AVOID_DOWN_WARN, BATTERY_LOW, BATTERY_SERIOUS }`
  - `interface DroneSettingsPort`:
    - `suspend fun read(field: Field): Any?` (null = no disponible);
    - `suspend fun write(field: Field, value: Any)` (lanza con el mensaje de DJI);
    - `suspend fun intRange(field: Field): IntRange?`, `suspend fun doubleRange(field: Field): ClosedFloatingPointRange<Double>?`;
    - `suspend fun setHomeToAircraft()`, `suspend fun setHomeToController()` (este lanza `UnsupportedOperationException` si no hay `KeyRcGPSInfo` válido).

    El tipo de valor por campo es Int (m, %), Double (m), Boolean, o `String` para los enums FAILSAFE (`GOHOME|HOVER|LANDING`) y AVOID_TYPE (`BRAKE|BYPASS|CLOSE`).
  - `sealed interface FieldState { object Unavailable; data class Value(val v: Any); data class Saved(val v: Any); data class Adjusted(val written: Any, val drone: Any); data class Error(val message: String, val v: Any?) }`
  - `class DroneSettingsController(port: DroneSettingsPort)`:
    - `suspend fun loadAll(): Map<Field, FieldState>`;
    - `fun check(field: Field, value: Any, current: Map<Field, FieldState>): Check`, que aplica `SettingsRules` con la RTH y la altura actuales;
    - `suspend fun apply(field: Field, value: Any): FieldState`: escribe, vuelve a leer, y devuelve `Saved`, `Adjusted` o `Error`;
    - al aplicar `AVOID_TYPE = BRAKE` también escribe `true` en las tres direcciones (spec).

- [ ] **Step 1: Escribir las pruebas que fallan (con un `FakeSettingsPort` en memoria)**

- `controller_loadAll_unavailableWhenNull`: un campo que el fake devuelve null → `Unavailable`.
- `controller_apply_writesThenReadsBack_saved`: `apply(HEIGHT_LIMIT, 250)` → `Saved(250)`; el fake registró la escritura.
- `controller_readBackDiffers_showsDroneValue`: el fake recorta a 200 → `Adjusted(250, 200)`.
- `controller_writeFailsWhenPortThrows`: el fake lanza `Exception("Aircraft disconnected")` → `Error("Aircraft disconnected", null)`.
- `controller_check_rthAboveHeight_rejected`: con `HEIGHT_LIMIT = Value(200)` en `current`, `check(RTH_HEIGHT, 220, current)` → `Rejected`.
- `controller_brake_enablesAllDirections`: `apply(AVOID_TYPE, "BRAKE")` → el fake recibió el tipo y `true` en UP, DOWN y HORIZONTAL.
- `controller_neverWritesOnLoad`: tras `loadAll()` el fake no registró escrituras.

- [ ] **Step 2: Correr y ver que fallan**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*DroneSettingsControllerTest"`
Expected: FAIL

- [ ] **Step 3: Implementar el controlador y `DjiDroneSettingsPort`**

`DjiDroneSettingsPort` usa `KeyManager` (claves de Global Constraints) y `PerceptionManager` (tipo; enabled, braking y warning por dirección; rango de distancias si el SDK lo da, si no `null`). Las ranuras DJI devuelven el texto de `IDJIError.description()` como mensaje. `setHomeToAircraft` usa `KeyHomeLocationUsingCurrentAircraftLocation`, como `DjiReturnHomePort`. `setHomeToController` lee `KeyRcGPSInfo` y escribe `KeyHomeLocation`. Hay que verificar el tipo de valor de `KeyRcGPSInfo` en el jar; si no trae lat/lon, lanzar `UnsupportedOperationException` y la UI oculta el botón.

- [ ] **Step 4: Correr las pruebas**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*DroneSettingsControllerTest"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/mx/com/nexusio/fly/drone/settings app/src/test/java/mx/com/nexusio/fly/drone/settings
git commit -m "Ajustes: lectura y escritura en el dron con confirmación"
```

---

### Task 5: Three Stop fija su freno y failsafe, y los restaura en tierra

**Files:**
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/onestop/ObstacleAvoidanceSetup.kt` (agregar `THREE_STOP`)
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/FlightActivity.kt` (`aplicarSeguridadObligatoria`, `onDestroy`)
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/onestop/ObstacleAvoidanceSetupTest.kt`

**Interfaces:**
- Consumes: `DjiObstacleAvoidancePort(store)`, `DjiReturnHomePort(store)` con `setFailsafe` (Task 3); `DroneRestoreProvider.restorer(ctx)` (Task 3).
- Produces: `ObstacleAvoidanceSetup.THREE_STOP: List<DirectionSetting>` = HORIZONTAL (2.5, 16.0), UPWARD (3.0, 10.0), DOWNWARD (3.0, 10.0).

- [ ] **Step 1: Prueba que falla**

`threeStop_appliesBrakeWithShortHorizontal`: `apply(fakePort, ObstacleAvoidanceSetup.THREE_STOP)` → el fake recibió BRAKE; HORIZONTAL braking 2.5 y warning 16.0; UP y DOWN braking 3.0 y warning 10.0; sin fallos.

- [ ] **Step 2: Correr y ver que falla**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*ObstacleAvoidanceSetupTest"`
Expected: FAIL (`THREE_STOP` no existe)

- [ ] **Step 3: Implementar**

- `THREE_STOP` en `ObstacleAvoidanceSetup`.
- En `FlightActivity.aplicarSeguridadObligatoria()`, dentro de un coroutine del `lifecycleScope` (no bloquear):
  - `DjiReturnHomePort(store).setFailsafe("HOVER")`;
  - `ObstacleAvoidanceSetup.apply(DjiObstacleAvoidancePort(store), THREE_STOP)`.
- Si hay fallos, toast `"El dron rechazó: <pasos>"`. Si el rechazo es el freno horizontal, el texto es `"El dron no acepta frenar a 2.5 m: Three Stop trabaja a 3.8 m de la pala"`.
- En `onDestroy`, lanzar `DroneRestoreProvider.restorer(this).restoreIfLanded()` en un `CoroutineScope(SupervisorJob() + Dispatchers.Main)` propio, como `restaurarDron` de One Stop.

- [ ] **Step 4: Correr pruebas y compilar**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*ObstacleAvoidanceSetupTest"` y luego `./gradlew.bat :app:compileDebugKotlin`
Expected: PASS / BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/mx/com/nexusio/fly/drone/onestop/ObstacleAvoidanceSetup.kt app/src/main/java/mx/com/nexusio/fly/drone/FlightActivity.kt app/src/test/java/mx/com/nexusio/fly/drone/onestop/ObstacleAvoidanceSetupTest.kt
git commit -m "Three Stop: freno propio (2.5 m) y failsafe, restaurados en tierra"
```

---

### Task 6: One Stop sube los límites si no alcanzan; restauración al aterrizar desde `MainActivity`

**Files:**
- Create: `app/src/main/java/mx/com/nexusio/fly/drone/onestop/MissionLimitsSetup.kt`
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/onestop/OneStopFlightActivity.kt` (`onCreate` cerca de `activarEvasionDeObstaculos()`, `programarVueltaACasa`, `restaurarDron`)
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/MainActivity.kt` (escuchar `KeyIsFlying`)
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/mx/com/nexusio/fly/drone/onestop/MissionLimitsSetupTest.kt`

**Interfaces:**
- Consumes: `MissionLimits.decide`, `maxHorizontalDistanceM`, `MARGIN_M` (Task 1); `ReturnHomePort.heightLimit/heightLimitRange/setHeightLimit/distanceLimit/distanceLimitRange/setDistanceLimit` (Task 3); `ReturnHomeSafety.climbHeightBeforeMeasuringM(hub, blade)` y `climbHeightAboveHomeM(turbine, home)` (existentes); `DroneRestoreProvider` (Task 3).
- Produces:
  - `object MissionLimitsSetup`:
    - `suspend fun ensureHeight(port: ReturnHomePort, neededM: Int): LimitOutcome`;
    - `suspend fun ensureDistance(port: ReturnHomePort, neededM: Int): LimitOutcome`;
    - con `sealed interface LimitOutcome { object Enough; data class Raised(val toM: Int); data class OutOfRange(val neededM: Int, val maxM: Int); data class Failed(val message: String) }`.
  - `ensureDistance` no toca nada si el límite de distancia está desactivado (`Enough`).
  - Strings:
    - `onestop_height_raised`: «Límite de altura subido a %1$d m para esta misión»;
    - `onestop_distance_raised`: «Límite de distancia subido a %1$d m para esta misión»;
    - `onestop_height_out_of_range`: «La misión necesita %1$d m de altura y el dron admite %2$d m»;
    - `onestop_distance_out_of_range`: «La misión necesita %1$d m de distancia y el dron admite %2$d m».

- [ ] **Step 1: Pruebas que fallan (fake `ReturnHomePort`)**

- `height_enough_noWrite`: límite 300, necesita 250 → `Enough`, sin escritura.
- `height_raised`: límite 200, necesita 230 → `Raised(240)`, `setHeightLimit(240)`.
- `height_outOfRange_noWrite`: rango 20..500, necesita 520 → `OutOfRange(520, 500)`.
- `height_portThrows_failed`: `setHeightLimit` lanza → `Failed`.
- `distance_disabled_enough`: `distanceLimit() = (false, 100)`, necesita 300 → `Enough`.
- `distance_raised`: `(true, 120)`, necesita 180 → `Raised(190)`.

- [ ] **Step 2: Correr y ver que fallan**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "*MissionLimitsSetupTest"`
Expected: FAIL

- [ ] **Step 3: Implementar `MissionLimitsSetup` y conectarlo**

- **Al abrir One Stop**, junto a `activarEvasionDeObstaculos()`:
  - `ensureHeight(returnHomePort, ReturnHomeSafety.climbHeightBeforeMeasuringM(hubHeightM, bladeLengthM))`;
  - `Raised` → `tvInfo` con `onestop_height_raised`; `OutOfRange` → `tvInfo` con `onestop_height_out_of_range` (no bloquea el vuelo manual).
- **En `programarVueltaACasa`**, antes de `rthHeightRange()`:
  1. `ensureHeight(port, max(needed, maxZ de waypoints redondeado hacia arriba))`, donde `needed = climbHeightAboveHomeM`.
  2. `ensureDistance(port, MissionLimits.maxHorizontalDistanceM(waypoints, homeLocal) + MissionLimits.MARGIN_M)`.
  3. `OutOfRange` o `Failed` en cualquiera → devolver el texto de `strings.xml` como motivo; la misión no se sube, igual que hoy con RTH insegura.

  Así `rthHeightRange()` ya lee el límite nuevo y no recorta la subida.
- **`restaurarDron()`**: la cámara sigue con `cameraPort.restorePrevious()`; en lugar de los dos `restorePrevious()` de Task 3, `DroneRestoreProvider.restorer(this).restoreIfLanded()`.
- **`MainActivity`**:
  - en `onResume`, `listen(KeyIsFlying)`: al pasar a `false`, `restorer.restoreIfLanded()` en IO;
  - al conectar el dron, intentar una vez;
  - con `APPLIED` o `PARTIAL`, toast «Se restauraron los ajustes del dron que cambió la misión» / «Algunos ajustes del dron no se pudieron restaurar»;
  - cancelar el listen en `onPause`.

- [ ] **Step 4: Correr pruebas y compilar**

Run: `./gradlew.bat :app:testDebugUnitTest` y luego `./gradlew.bat :app:compileDebugKotlin`
Expected: PASS / BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add -A app/src/main app/src/test
git commit -m "One Stop: sube límites de altura y distancia si no alcanzan; restauración al aterrizar"
```

---

### Task 7: Rediseño de la pantalla de Ajustes por secciones

**Files:**
- Modify: `app/src/main/res/layout/activity_aircraft_settings.xml` (reescrito)
- Create: `app/src/main/res/layout/view_nx_setting_row.xml` (fila: título, nota, campo, botón «Aplicar», estado)
- Modify: `app/src/main/java/mx/com/nexusio/fly/drone/AircraftSettingsActivity.kt`
- Modify: `app/src/main/res/values/strings.xml`

**Interfaces:**
- Consumes: `DroneSettingsController`, `DjiDroneSettingsPort`, `Field`, `FieldState`, `Check` (Task 1 y 4); `DroneRestoreProvider.restorer` (Task 3).

- [ ] **Step 1: Layout**

- Barra superior con «Ajustes de aeronave» y volver.
- Debajo, `TabLayout` (Material, ya en dependencias si `MaterialButton` compila; si no, una fila de 5 botones de texto) con: «Estado del dron», «Vuelo», «Seguridad», «Origen», «Aplicación». Un contenedor muestra solo la sección activa, cada una en su `ScrollView`.
- Estado: las 7 tarjetas actuales con sus IDs.
- Vuelo: altura máxima; interruptor + distancia máxima; altura RTH.
- Seguridad: pérdida de señal (3 opciones); evasión (Frenar / Esquivar / Desactivada); 6 distancias (horizontal, arriba y abajo, freno y aviso); batería aviso y crítica (%).
- Origen: «En el dron», «En el control».
- Aplicación: actualizaciones e historial, con sus IDs actuales.
- Aviso superior «Conecta el dron para ver y cambiar sus ajustes» visible sin conexión.

- [ ] **Step 2: Notas fijas de misión (strings)**

- `settings_note_failsafe`: «En One Stop: regresa a casa · En Three Stop: mantiene posición»
- `settings_note_avoidance`: «En One Stop: frena a 3 m · En Three Stop: frena a 2.5 m (siempre activa en misión)»
- `settings_note_rth`: «En One Stop la ajusta la misión por tramo»
- `settings_note_limits`: «Las misiones lo suben si la turbina lo necesita y lo restauran al aterrizar»

- [ ] **Step 3: Conectar `AircraftSettingsActivity`**

- **Se eliminan:** `cargarYEnviarConfiguracion`, `enviarParametroAlDron`, `configurarBotonesDeAjuste`, `configurarSpinners`, `configurarSlidersSensores` y el uso de `max_height`, `rth_height` y `max_radius`. Antes, verificar con `grep` que nadie más las lee.
- **Al abrir y al conectarse el dron:**
  1. `restorer.restoreIfLanded()`;
  2. `controller.loadAll()`;
  3. pintar cada fila: `Unavailable` → «No disponible en este dron», deshabilitada.
- **«Aplicar» en una fila:**
  1. `controller.check(...)`.
  2. Según el resultado:
     - `Rejected` → mensaje en la fila (color `nx_critical`), sin enviar;
     - `NeedsPermitConfirm` → `AlertDialog` con el texto exacto de Global Constraints; al aceptar se aplica.
  3. `controller.apply(...)`, y la fila muestra según el estado:
     - `Saved` → «Guardado en el dron ✓» (`nx_telemetry`);
     - `Adjusted` → «El dron guardó %s» (`nx_caution`);
     - `Error` → el mensaje (`nx_critical`).
- **Sin dron conectado:** filas deshabilitadas.
- **Origen «En el control»:** si `setHomeToController` lanza `UnsupportedOperationException`, el botón se oculta.

- [ ] **Step 4: Compilar y pruebas**

Run: `./gradlew.bat :app:compileDebugKotlin` y luego `./gradlew.bat :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL / PASS

- [ ] **Step 5: Commit**

```bash
git add -A app/src/main
git commit -m "Ajustes: rediseño por secciones con lectura y escritura reales en el dron"
```

---

### Task 8: Verificación final y lista de prueba en campo

**Files:**
- Create: `docs/superpowers/plans/2026-12-14-ajustes-control-pruebas-campo.md`

- [ ] **Step 1: Suite completa**

Run: `./gradlew.bat :app:testDebugUnitTest` y luego `./gradlew.bat :app:compileDebugKotlin`
Expected: PASS / BUILD SUCCESSFUL. No generar APK.

- [ ] **Step 2: Escribir la lista de prueba en campo, con el resultado esperado de cada punto**

1. Abrir Ajustes sin dron: campos bloqueados y nada enviado.
2. Con dron: los valores coinciden con DJI Pilot.
3. Altura 250 m: aparece la confirmación y luego «Guardado ✓».
4. RTH mayor que la altura máxima: rechazada.
5. Pérdida de señal en «Aterrizar»: se ve igual en DJI Pilot.
6. Three Stop: al entrar, freno horizontal 2.5 m; al aterrizar y salir vuelve lo que tenía Ajustes.
7. One Stop con límite en 120 m en una turbina de más de 120 m: aviso «subido a N m»; al aterrizar vuelve a 120.
8. Cerrar la app en vuelo tras One Stop: al aterrizar con la app abierta se restaura.

- [ ] **Step 3: Commit**

```bash
git add docs/superpowers/plans/2026-12-14-ajustes-control-pruebas-campo.md
git commit -m "Ajustes: lista de prueba en campo"
```
