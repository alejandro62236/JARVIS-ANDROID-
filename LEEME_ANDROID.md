# JARVIS Android (proyecto Gradle / Kotlin)

ESTADO HONESTO: este proyecto NO fue compilado ni probado (el entorno donde lo escribí no tiene
Android SDK ni Internet). Verifiqué que los XML y el JavaScript son válidos; el Kotlin está sin compilar.
Si el primer build marca errores, pega el mensaje y se corrige.

## Compilar sin instalar nada (GitHub Actions, gratis)
1. Crea un repositorio en GitHub y sube TODO el contenido de esta carpeta (incluida `.github/`).
2. Pestaña Actions > "Build APK" > Run workflow (o se lanza solo al hacer push a `main`).
3. Al terminar (~5-10 min) descarga el artefacto `jarvis-apk` > descomprime > `app-debug.apk`.

## Compilar con Android Studio (PC)
1. File > Open > carpeta `JARVIS_Android`. Deja que sincronice Gradle (usa JDK 17).
2. Build > Build APK(s). Resultado: `app/build/outputs/apk/debug/app-debug.apk`.

## Instalar
Pasa el APK al teléfono > ábrelo > permite "instalar apps desconocidas" > Instalar.

## Primer uso
1. AJUSTES > pega tu API key de OpenAI (la de tu `.env`) y el modelo (por defecto gpt-4o-mini) > GUARDAR.
2. AJUSTES > "Permiso Mostrar sobre otras apps" (solo necesario para abrir apps con la pantalla de JARVIS cerrada).
3. 🎙 ACTIVAR VOZ > concede micrófono y notificaciones. Di "Hola JARVIS" y la orden.

## Qué hay (todo implementado en el código)
- Cerebro: API de OpenAI (chat/completions) con la misma PERSONALIDAD y 12 mensajes de historial (SQLite, máx. 80).
- Voz: SpeechRecognizer (es-MX) + TextToSpeech (es-MX), activación "Hola JARVIS" en servicio en primer plano.
- Herramientas locales de server.py: hora, fecha, calculadora, "guarda nota", "mis notas".
- Android: abrir YouTube, WhatsApp, batería (con APIs nativas, ya sin Termux) y "abre <app>" genérico (nuevo).
- Interfaz: tu index.html con HUD animado, botón AJUSTES.

## Cambios respecto a tu versión Termux
- Corregido: el botón HORA/FECHA mandaba "¿Qué hora es?" con signos y no coincidía con la herramienta local; ahora se ignoran ¿?¡!.
- "guarda nota" también acepta sin dos puntos (el dictado no suele poner ":").
- No existe el endpoint /notes (solo servidor Termux). Las notas se leen con "mis notas".
- `termux_original/` conserva TODO lo tuyo intacto (server.py, android_tools.py, index.html, PWA).

## Límites conocidos
- ChatGPT = API de OpenAI con tu clave y saldo; no usa tu suscripción de ChatGPT.
- La API key se guarda en almacenamiento privado de la app sin cifrado adicional.
- Con la pantalla apagada o la app en segundo plano, el reconocimiento de voz depende del fabricante
  (ahorro de batería). Desactiva la optimización de batería para JARVIS. Mantiene pantalla encendida mientras la voz está activa y la app visible.
- Abrir apps desde segundo plano: Android puede bloquearlo aunque haya permiso (más en Android 15+);
  con la app en pantalla funciona de forma fiable. JARVIS lo avisa con otra frase en ese caso.
- El reconocedor de Google puede producir un pitido al reiniciar la escucha en algunos teléfonos.
- Requiere Android 8.0+ y servicio de voz de Google para reconocimiento.

## Novedades (versión 3)
- Navegador: «abre el navegador», «abre Chrome», «abre Google», «busca gatos en Google».
- Cualquier app instalada: «abre <nombre>» (con alias: mapas, correo, tienda).
- Memoria: «recuerda que me gusta el café», «mi nombre es Alejandro», «qué sabes de mí», «olvida eso» / «olvida todo».
- Memoria automática (activable en AJUSTES): tras cada charla, una segunda llamada a OpenAI extrae datos
  personales duraderos y los guarda en el teléfono (máx. 100). Se envían a OpenAI como contexto en cada pregunta.
- Si algo no se reconoce, la pantalla muestra «Escuché: …» con el texto recibido.

## Versión 4: habilidades (function calling)
ChatGPT ahora decide qué herramienta usar. Habilidades: buscar_contacto, llamar, ver_agenda, crear_evento,
enviar_whatsapp, redactar_correo, leer_correos_nuevos, abrir_app, buscar_en_google, recordar_dato, guardar_nota.
- Calendario/contactos: AJUSTES > PERMISOS (contactos y calendario).
- Enviar WhatsApp, correo, llamar y crear eventos SOLO abren el borrador: tú tocas enviar/llamar/guardar.
- Teléfonos de 10 dígitos se envían a WhatsApp con código de país 52 (México); cámbialo en Skills.kt (CODIGO_PAIS).
- Leer correo: solo Gmail por IMAP, solo lectura. Activa la verificación en 2 pasos de Google, crea una
  «contraseña de aplicación» y pégala en AJUSTES con tu dirección. Se guarda sin cifrar en el teléfono.
- Agregar una habilidad nueva: definirla en Skills.definiciones() y añadir su caso en Skills.ejecutar().
- Si el build falla por la librería de correo (android-mail), quítala de app/build.gradle.kts y borra leerCorreos.

## Versión 5: cuidado proactivo y voz tipo JARVIS
- Cuidado: cada hora (30 min / 1 h / 2 h en AJUSTES) JARVIS te pregunta si todo bien y te sugiere qué hacer según la hora,
  el día (laborable o fin de semana) y tu calendario del teléfono. El primer aviso del día es un «buenos días» con tu agenda.
  Solo entre 08:00 y 22:00 y sin interrumpir si hablaron hace menos de 10 min. Botón «PROBAR CUIDADO AHORA».
  Si la app está abierta o la voz activa, te lo dice en voz alta; si no, llega como notificación (pide el permiso en AJUSTES > PERMISOS).
  Android reparte las tareas periódicas con margen, así que la hora exacta puede variar unos minutos; desactiva la
  optimización de batería para JARVIS para que sea más puntual. Por voz: «activa/desactiva el cuidado».
- Voz: usa la voz neuronal de OpenAI `onyx` con estilo grave y sereno (cuesta unos centavos por frase). No imita la voz
  del actor de las películas. Se puede apagar en AJUSTES; si falla usa la voz del teléfono (ahora más grave).
- No incluye modo pantalla: eso es de la versión de laptop.

## Versión 6: escucha continua sin pitidos y con conversación
Problema: el reconocedor de Google se reinicia cada pocos segundos (pitido y parpadeo del indicador del micrófono).
Solución: con una AccessKey GRATIS de Picovoice (console.picovoice.ai) pegada en AJUSTES:
- «Jarvis» se detecta dentro del teléfono con Porcupine (el audio no sale del teléfono hasta oír la palabra). Sin pitidos
  y sin reinicios constantes. Al oírte vibra suavemente.
- Tu orden se graba hasta que callas y se transcribe con OpenAI (gpt-4o-mini-transcribe; si falla, whisper-1).
- Conversación: tras cada respuesta quedan ~7 s para seguir hablando sin repetir «Jarvis». Se cierra al callarte o al decir
  «gracias», «eso es todo», «adiós». Tras un aviso de cuidado hay ~10 s para contestar.
- Funciona con la app en segundo plano gracias al servicio de micrófono: activa la voz una vez y úsalo desde otras apps.
- Sin AccessKey se usa el reconocedor básico anterior (con pitidos).
Límites: el punto verde del micrófono de Android se ve mientras escuche (no se puede quitar); tras reiniciar el teléfono o
cerrar la app a la fuerza hay que volver a pulsar ACTIVAR VOZ (Android 14+ no permite iniciar el micrófono solo);
desactiva la optimización de batería de JARVIS; para abrir apps desde segundo plano hace falta el permiso «Mostrar sobre
otras apps». «Jarvis» se detecta con un modelo en inglés: con acento español puede fallar a veces (sensibilidad 0,7).

## Versión 7: «Jarvis» sin cuenta (Vosk) en lugar de Picovoice
Ya no hace falta ninguna AccessKey. La detección de «Jarvis» usa Vosk con el modelo pequeño en español
(vosk-model-small-es-0.42, Apache 2.0), 100 % dentro del teléfono.
- El modelo (~39 MB) NO está en el repositorio: el flujo de GitHub lo descarga al compilar y lo mete en la APK
  (por eso la APK pesa unos 50 MB más). Para compilar en Android Studio, descárgalo y copia su contenido a
  app/src/main/assets/model-es/ y crea ahí un archivo `uuid` con cualquier texto.
- La primera vez que activas la voz, la app copia el modelo (unos segundos). Después arranca rápido.
- Como el modelo es de español, «Jarvis» se reconoce por variantes (jarvis, yarvis, harvis, jarbis...). Si no te oye o se
  activa sola, ajusta el patrón `patron` en WakeVosk.kt.
- Consume más batería y ~300 MB de RAM mientras escucha (decodifica voz continuamente).
- Si el modelo no carga o no hay API key de OpenAI, usa el reconocedor básico (con pitidos).

## Versión 8: diagnóstico de la voz
- AJUSTES > «Modo diagnóstico»: mientras espera «Jarvis» muestra «Oigo: …» con lo que decodifica; sirve para ver si te oye y cómo
  escribe «Jarvis» (el patrón se ajusta en WakeVosk.kt). Apágalo cuando ya funcione.
- ESTADO muestra el «Motor de voz» (Vosk, reconocedor básico, o por qué falló).
- Patrón de «Jarvis» más amplio (carbis, marvis, «ya ves»…) y vigilancia para que una voz atascada no bloquee la escucha.
- Si no abre el micrófono, lo avisa y cambia al reconocedor básico.
