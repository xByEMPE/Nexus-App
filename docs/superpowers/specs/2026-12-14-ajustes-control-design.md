# Ajustes del control: que todo se escriba en el dron, y rediseño

Fecha: 2026-12-14 · Estado: diseño aprobado en conversación (opción A); pendiente de aprobar este documento.

## Intención

El piloto debe poder dejar el dron configurado desde Nexus App, sin pasar por DJI Pilot. Lo que ve en Ajustes tiene que ser lo que el dron tiene de verdad. Hoy la pantalla (`AircraftSettingsActivity.kt` + `activity_aircraft_settings.xml`) está amontonada y casi todo es decorativo.

**Cómo está hoy:**
- Altura máxima, altura RTH y distancia máxima sí se envían al dron, pero hay dos problemas:
  - Se reenvían solas cada vez que se abre la pantalla, con los valores guardados en el teléfono (por defecto 200 / 220 / 120 m).
  - Como RTH 220 > altura 200, el dron rechaza la altura RTH, y el error solo va a `Log`.
- «Pérdida de señal» (solo «Hover»), «Acción de sensores», el deslizador «Freno / alerta» y el botón «Punto de origen → En control» no envían nada.
- La pantalla nunca lee los valores actuales del dron.

## Metas

1. Cada ajuste visible se lee del dron al abrir y se escribe en el dron al cambiarlo. El resultado se confirma volviendo a leerlo y se muestra junto al campo, no en un toast.
2. Una pantalla ordenada por secciones, en lugar de todo junto.
3. Las misiones conservan sus propias reglas de seguridad (opción A, decidida por el usuario), y la pantalla lo dice.
4. Volar sobre 200 m debe funcionar. Hay aerogeneradores más altos y NEXUS tiene permisos especiales para volar a esas alturas (dicho por el usuario). La app no debe poner topes propios por debajo de lo que acepta el dron.

## No metas

- No se tocan los desbloqueos de zonas GEO/FlySafe de DJI (zonas de altura restringida por DJI): se hacen con la cuenta DJI y no con estos ajustes. La pantalla solo lo menciona si el dron rechaza un valor por ese motivo, en caso de que el SDK lo distinga.
- No se cambian las reglas de seguridad de las misiones (One Stop: RTH ante pérdida de enlace, freno a 3 m y aviso a 16/10 m, altura RTH por tramo; Three Stop: hover ante pérdida de enlace).
- No se reestilizan las pantallas de vuelo (`FlightActivity`, `OneStopFlightActivity`). Solo se les agregan comportamientos (regla vigente del proyecto).
- Ajustes de cámara, gimbal o transmisión: fuera.

## Anti-metas (sería un fracaso aunque funcione)

- Que al abrir Ajustes se cambie algo en el dron sin que el piloto lo pida.
- Que la pantalla muestre «guardado» y el dron tenga otro valor.
- Que un ajuste de Ajustes desactive en misión una protección que la misión necesita (p. ej. la evasión apagada durante One Stop).

## Enfoques considerados

- **A — Las misiones conservan sus reglas y Ajustes manda en el vuelo manual (ELEGIDO por el usuario).** Junto a cada ajuste que una misión sobrescribe se indica qué hace la misión («En One Stop: regresa a casa»).
- B — Ajustes manda siempre, también en misión. Descartado: permitiría anular lo que evita el contacto detrás del rotor (resultado de la simulación de One Stop).
- C — Intermedio: las distancias de freno y aviso de Ajustes se usan en misión, con mínimo. Descartado en favor de A, por simple y porque las distancias de One Stop ya están validadas.

## Diseño

### Secciones de la pantalla

La pantalla es horizontal (control con pantalla). Arriba hay pestañas o una columna lateral con estas secciones; solo se ve una a la vez. El componente concreto queda a criterio del constructor, con la paleta y los estilos `nx_` existentes.

```
[ Estado del dron ] [ Vuelo ] [ Seguridad ] [ Origen ] [ Aplicación ]
```

1. **Estado del dron:** las 7 tarjetas de salud actuales (Propulsión, Aviónica, …), sin cambiar su lógica.
2. **Vuelo:**
   - Altura máxima (m).
   - Distancia máxima, con interruptor para activarla y valor en m.
   - Altura de regreso a casa, RTH (m).
3. **Seguridad:**
   - Al perder la señal: Regresar a casa / Mantener posición / Aterrizar (`KeyFailsafeAction`: GOHOME / HOVER / LANDING).
   - Evasión de obstáculos: Frenar / Desactivada (`PerceptionManager`, `ObstacleAvoidanceType` BRAKE / CLOSE).
   - Distancia de freno y de aviso, para horizontal, arriba y abajo (`PerceptionManager` braking/warning distance por dirección).
   - Umbrales de batería baja y muy baja, si el dron expone las claves en MSDK 5.20.1. **Propuesta de Claude**, cubre el «etc.» del usuario; si las claves no existen, se omite.
4. **Origen:** fijar el punto de casa en la posición del dron (ya funciona) o en la del control. Lo del control solo si MSDK 5.20.1 da la posición GPS del control; si no, se quita el botón.
5. **Aplicación:** buscar actualizaciones e historial de versiones (sin cambios de lógica).

Bajo los campos que una misión sobrescribe va una nota fija, por ejemplo:
- Pérdida de señal: «En One Stop: regresa a casa · En Three Stop: mantiene posición».
- Evasión: «En One Stop: frena a 3 m (siempre activa)».
- Altura RTH: «En One Stop la ajusta la misión por tramo».

### Comportamiento

- **Al abrir y al conectarse el dron**, se lee cada valor del dron y se muestra. El primer `onResume` con `KeyConnection = true` cuenta como conexión.
- **Sin dron conectado**, los campos de Vuelo, Seguridad y Origen quedan bloqueados con el aviso «Conecta el dron para ver y cambiar sus ajustes». Ya no se usan valores guardados en el teléfono como fuente de verdad, y nada se envía solo al abrir. Las preferencias `max_height`, `rth_height` y `max_radius` dejan de usarse; si otro código las lee, el constructor lo verifica.
- **Al cambiar un valor:**
  1. Se valida contra el rango que acepta el dron, leído de las claves de rango (`KeyHeightLimitRange`, `KeyDistanceLimitRange`, `KeyGoHomeHeightRange`, o su equivalente en 5.20.1).
  2. La altura RTH no puede pasar de la altura máxima. Si el piloto baja la altura máxima por debajo de la RTH, la pantalla lo avisa y no envía nada.
  3. Se envía y, con éxito, se vuelve a leer del dron.
  4. Junto al campo aparece «Guardado en el dron ✓» o el motivo del error de DJI (texto de `IDJIError`, traducido cuando sea uno conocido).
  5. Si la lectura devuelve otro valor, se muestra el leído.
- **Altura máxima:** el campo acepta todo el rango del dron (DJI llega a 500 m o más según el modelo), sin tope propio de la app. Si el piloto sube sobre 120 m, se le confirma una vez: «Volar sobre 120 m requiere permiso de la autoridad. ¿Continuar?».
- **Altura máxima en misión (One Stop):** antes de despegar, la misión calcula la altura más alta que alcanzará (torre + pala + margen, con los datos que ya usa la misión). Si el límite del dron es menor:
  - lo sube al necesario más 10 m, dentro del rango del dron;
  - avisa «Límite de altura subido a N m para esta misión»;
  - al salir lo restaura, igual que ya hace con RTH y evasión.

  Si el rango del dron no alcanza, la misión no arranca y lo explica. **Propuesta de Claude**, sigue la opción A: la misión fija lo que necesita y restaura al salir.
- **Cuándo sube One Stop el límite (decisión de Claude, tras la revisión):** se revisa dos veces.
  - Al abrir la pantalla de One Stop, con la altura de buje y el largo de pala tecleados (`climbHeightBeforeMeasuringM`). Así el piloto puede llegar al buje para medir.
  - Antes de subir la misión (`programarVueltaACasa`), con la geometría medida.

  La «altura más alta» incluye la altura de subida del RTH (`climbHeightAboveHomeM`). Así el límite no recorta la RTH (`climbClamped`). Si en la segunda revisión el rango del dron no alcanza, la misión no se sube y se avisa; el piloto sigue en manual.
- **Distancia máxima en One Stop (decisión de Claude):** misma regla que la altura. Si el límite está activo y es menor que la distancia más lejana de la misión al punto de casa más un margen, se sube, se avisa y se restaura al salir.
- **Restaurar en el aire (decisión de Claude):** los ajustes que una misión cambió se restauran solo con el dron en tierra (`KeyIsFlying = false`). Si la pantalla de misión se cierra en vuelo, la restauración queda pendiente y se guarda en el teléfono. La aplica la app al aterrizar el dron (escuchando `KeyIsFlying` desde `MainActivity`). Nunca se pone un límite de altura por debajo de la altura actual. Vale para One Stop y para el failsafe de Three Stop.
- **Control de evasión (decisión de Claude):** muestra el tipo real que tiene el dron: Frenar (BRAKE), Esquivar (BYPASS, solo si el dron lo reporta) o Desactivada (CLOSE).
  - «Desactivada» solo cambia el tipo a CLOSE; no apaga las direcciones una por una.
  - Elegir «Frenar» también activa las tres direcciones.
  - No se exponen interruptores por dirección.
- **Evasión en Three Stop (decisión del usuario, 2026-12-14):** Three Stop fija su propia regla de freno al entrar y la restaura al salir, igual que One Stop y con la misma regla de restaurar solo en tierra. Mantiene el dron a 3.8 m de la pala (`DistanceHold`), así que el freno horizontal debe quedar por debajo de esa distancia.
  - Propuesta de Claude: horizontal 2.5 m de freno con aviso a 16 m; arriba y abajo 3 m con aviso a 10 m.
  - Se reutiliza `ObstacleAvoidanceSetup` con otra lista de valores.
  - Si el rango del dron no permite un freno horizontal menor que la distancia de trabajo, se avisa al piloto al entrar.
  - En Ajustes, la nota de Evasión dice también «En Three Stop: frena a 2.5 m (siempre activa)».
- **Three Stop:** hoy fuerza `FailsafeAction.HOVER` al entrar y no lo restaura. Debe guardar el valor previo y restaurarlo al salir, para que el valor de Ajustes vuelva a regir el vuelo manual.

### Decisiones del usuario

- Opción A: las misiones conservan sus reglas.
- Hay que poder volar sobre 200 m; NEXUS tiene permisos.
- Rediseño por secciones, sin amontonar.

### Decisiones de Claude (el usuario puede corregirlas)

- Pestañas por sección.
- Confirmar leyendo de vuelta, con mensaje junto al campo.
- Bloquear sin dron, en vez de mostrar valores del teléfono.
- Aviso una vez al pasar de 120 m.
- One Stop sube el límite de altura si no alcanza y lo restaura.
- Three Stop restaura el failsafe.
- Umbrales de batería, si existen las claves.

## Restricciones

- MSDK 5.20.1 (no se actualiza en este trabajo). Modelos en uso: los que ya soporta la app. Cada clave se verifica en el SDK antes de usarla; un ajuste que el dron conectado no soporta se oculta o se muestra como «No disponible en este dron».
- Llamadas DJI con callbacks: sin bloquear el hilo principal. Seguir el patrón de puertos con interfaz (`ReturnHomePort`, `ObstacleAvoidancePort`) para poder probar la lógica sin dron.
- Lógica pura con pruebas unitarias (JUnit, como `license/`): validación de rangos, RTH ≤ altura máxima, altura necesaria de la misión, y decisión de subir o no el límite y a cuánto.
- Textos en español, paleta y estilos `nx_` del rediseño (`docs/superpowers/specs/2026-11-20-rediseno-interfaz-nexus-design.md`).

## Queda a criterio del constructor

- El componente de pestañas o navegación y el reparto de archivos (p. ej. un fragmento por sección o vistas en un solo layout).
- Los nombres y la estructura de los puertos y clases de lógica.
- El margen exacto de la altura de misión, si el código de One Stop ya define uno.
- El texto exacto de los mensajes de error de DJI.
