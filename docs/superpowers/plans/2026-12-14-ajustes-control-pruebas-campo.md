# Ajustes del control: lista de prueba en campo

- Rama: `ajustes-control`
- Fecha: 2026-12-14
- Nota: Probar con el APK 4.1.1 cuando se genere.

Cada punto tiene sus pasos, el resultado esperado y una línea para anotar el resultado.

1. **Abrir Ajustes sin dron**
   - **Pasos:** Con el dron apagado o desconectado, abrir Ajustes de aeronave.
   - **Resultado esperado:** Aviso «Conecta el dron para ver y cambiar sus ajustes». Los campos están bloqueados y no se envía nada al dron.
   - **Resultado: ☐ OK ☐ Falla — notas:**

2. **Valores con dron conectado**
   - **Pasos:** Conectar el dron y abrir Ajustes. Comparar cada valor con DJI Pilot.
   - **Resultado esperado:** Los valores coinciden con DJI Pilot. Cada campo muestra «En el dron: …». Un ajuste que el dron no soporta muestra «No disponible en este dron».
   - **Resultado: ☐ OK ☐ Falla — notas:**

3. **Altura máxima sobre 120 m**
   - **Pasos:** En «Vuelo», poner la altura máxima en 250 m y pulsar «Aplicar».
   - **Resultado esperado:** Aparece «Volar sobre 120 m requiere permiso de la autoridad. ¿Continuar?». Al pulsar «Continuar» se ve «Enviando al dron…» y luego «Guardado en el dron ✓». La confirmación aparece solo al cruzar 120 m.
   - **Resultado: ☐ OK ☐ Falla — notas:**

4. **RTH mayor que la altura máxima**
   - **Pasos:** Poner la altura de regreso (RTH) en un valor mayor que la altura máxima y pulsar «Aplicar».
   - **Resultado esperado:** Se rechaza y no se envía. Mensaje: «La altura de regreso no puede pasar la altura máxima (N m)».
   - **Resultado: ☐ OK ☐ Falla — notas:**

5. **Pérdida de señal en «Aterrizar»**
   - **Pasos:** En «Seguridad», elegir «Aterrizar» en «Si se pierde la señal del control» y aplicar. Abrir DJI Pilot y revisar la misma opción.
   - **Resultado esperado:** Se ve «Guardado en el dron ✓» y DJI Pilot muestra la misma acción (aterrizar).
   - **Resultado: ☐ OK ☐ Falla — notas:**

6. **Three Stop: evasión y restauración**
   - **Pasos:** Anotar la evasión actual de Ajustes. Entrar a Three Stop y revisar la distancia de freno horizontal. Aterrizar, salir y volver a abrir Ajustes.
   - **Resultado esperado:** Al entrar, freno horizontal 2.5 m. Al aterrizar y salir, Ajustes vuelve a mostrar lo que tenía antes. Se ve «Se restauraron los ajustes del dron que cambió la misión».
   - **Resultado: ☐ OK ☐ Falla — notas:**

7. **One Stop con límite en 120 m en una turbina de más de 120 m**
   - **Pasos:** Dejar la altura máxima en 120 m. Iniciar One Stop en una turbina de más de 120 m.
   - **Resultado esperado:** Aviso «Límite de altura subido a N m para esta misión». Al aterrizar, el límite vuelve a 120 m.
   - **Resultado: ☐ OK ☐ Falla — notas:**

8. **Cerrar la app en vuelo tras One Stop**
   - **Pasos:** Después de One Stop, cerrar la app con el dron en el aire. Aterrizar y abrir la app.
   - **Resultado esperado:** Con la app abierta y el dron en tierra, se restauran los ajustes («Se restauraron los ajustes del dron que cambió la misión»).
   - **Resultado: ☐ OK ☐ Falla — notas:**

9. **Cambiar de 250 m a 260 m**
   - **Pasos:** Con el límite ya en 250 m, poner 260 m y pulsar «Aplicar».
   - **Resultado esperado:** No aparece la confirmación de permiso. Se guarda directamente: «Guardado en el dron ✓».
   - **Resultado: ☐ OK ☐ Falla — notas:**

10. **Origen en el control sin GPS**
    - **Pasos:** En «Origen», elegir «En el control» con el control sin señal GPS.
    - **Resultado esperado:** Mensaje «El control aún no tiene GPS; inténtalo en unos segundos». La opción «En el control» sigue visible.
    - **Resultado: ☐ OK ☐ Falla — notas:**

11. **Desconectar el dron con Ajustes abierto**
    - **Pasos:** Con Ajustes abierto, desconectar el dron. Después reconectarlo.
    - **Resultado esperado:** Aviso «Conecta el dron para ver y cambiar sus ajustes» y filas bloqueadas. Al reconectar, se recargan los valores del dron.
    - **Resultado: ☐ OK ☐ Falla — notas:**

12. **Apagar el dron justo después de «Aplicar»**
    - **Pasos:** Cambiar un valor, pulsar «Aplicar» y apagar el dron de inmediato.
    - **Resultado esperado:** La fila muestra un error (por ejemplo «El dron no respondió»), nunca «Guardado en el dron ✓».
    - **Resultado: ☐ OK ☐ Falla — notas:**

13. **Evasión «Frenar» desde Ajustes**
    - **Pasos:** En «Evasión de obstáculos», elegir «Frenar» y aplicar. Abrir DJI Pilot.
    - **Resultado esperado:** En DJI Pilot quedan activas las tres direcciones (horizontal, arriba y abajo).
    - **Resultado: ☐ OK ☐ Falla — notas:**

14. **Batería crítica mayor o igual que la de aviso**
    - **Pasos:** En «Batería», poner «Batería crítica» mayor o igual que «Aviso de batería baja» y pulsar «Aplicar».
    - **Resultado esperado:** Se rechaza con el mensaje «El nivel crítico debe ser menor que el de aviso». No se envía nada.
    - **Resultado: ☐ OK ☐ Falla — notas:**
