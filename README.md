# SubFlow

Traductor Android de subtítulos con español como idioma de destino. Usa Kotlin, Jetpack Compose y Material 3. GitHub Actions compila las APK y publica versiones firmadas desde etiquetas de versión.

## Estructura

~~~text
SubFlow/
├── .gitignore
├── README.md
├── .github/workflows/android.yml
├── build.gradle.kts
├── gradle/
├── gradlew / gradlew.bat
├── gradle.properties
├── scripts/sign-release.sh
├── settings.gradle.kts
├── app/                        # Pantallas Compose, ViewModel, historial y servicio en primer plano
├── subtitle/                   # Detección, lectura, escritura y pruebas de formatos
├── translation/                # Procesamiento, Gemini y Opus-MT CPU
└── translation-android/        # ML Kit, almacenamiento de clave y runtime ONNX para Android
~~~

## Compilar y ejecutar las pruebas

1. Instala JDK 17 y comprueba la configuración con `java -version`. Usa `.\gradlew.bat` en PowerShell o `bash ./gradlew` en Linux y macOS. El Wrapper descarga Gradle 8.14 y verifica su SHA-256.
2. En PowerShell, desde la raíz del proyecto, ejecuta `.\gradlew.bat --configure-on-demand :subtitle:test :translation:test`. Los informes se generan en `subtitle/build/reports/tests/test/index.html` y `translation/build/reports/tests/test/index.html`.
3. Instala Android SDK Platform 36, Build Tools 35.0.0 y Platform Tools con SDK Manager. Configura `ANDROID_HOME` con la ruta del SDK. Ejecuta `.\gradlew.bat :app:assembleDebug`.
4. Conecta un dispositivo Android 8.0 o superior con depuración USB, o abre un emulador. Consulta la ABI con `adb shell getprop ro.product.cpu.abi` e instala la variante correspondiente, por ejemplo `adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`. Se generan variantes `arm64-v8a`, `armeabi-v7a` y `x86_64`.
5. Para verificar la optimización, ejecuta `.\gradlew.bat :app:assembleRelease`. Las variantes optimizadas con R8 se generan en `app/build/outputs/apk/release/`. El flujo de publicación firma esas variantes.

## GitHub Actions

El flujo **Android APK** corre al abrir o actualizar un pull request, al hacer push a cualquier rama o al iniciarlo manualmente desde **Actions**. Descarga las APK desde el artefacto **subflow-debug-apks** y los informes desde **test-reports**. Para instalar en el Infinix Note 30 con Android ARM de 64 bits, elige `app-arm64-v8a-debug.apk`.

El CI instala Android SDK 36 y Build Tools 35.0.0. Ejecuta las pruebas de parsers, traducción y búsqueda sin descargar modelos. Las pruebas con pesos de Opus-MT y archivos reales de AnimeTosho se activan por separado con rutas locales.

<<<<<<< HEAD
### Publicación firmada

En **Settings → Secrets and variables → Actions**, configura estos secretos de repositorio. Si ya tienes los equivalentes con prefijo `ANDROID_`, el workflow también los admite.

| Secret | Valor |
| --- | --- |
| `KEYSTORE_BASE64` | Contenido de tu archivo `.p12` o `.jks`, convertido a Base64 |
| `KEYSTORE_PASSWORD` | Contraseña del almacén |
| `KEY_ALIAS` | Alias de la clave que elegiste al generarla |
| `KEY_PASSWORD` | Contraseña de esa clave. Con PKCS12 normalmente coincide con la del almacén |

Guarda el almacén fuera del repositorio. Las claves de Gemini, OpenSubtitles y SubDL se introducen dentro de la app.

**Sign and publish release** se ejecuta cuando haces push de un tag. En push de rama, pull request o ejecución manual, es normal que aparezca como **Skipped**. El tag debe coincidir con `versionName` en `app/build.gradle.kts` y `versionCode` debe aumentar respecto a la publicación anterior. Por ejemplo, después de subir el commit de la versión actual `0.2.0`, desde ese mismo commit ejecuta:

```powershell
git tag -a v0.2.0 -m "SubFlow 0.2.0"
git push origin v0.2.0
```

Tras las pruebas, el flujo firma y verifica las tres APK, genera `SHA256SUMS.txt` y publica los archivos en **Releases**. Las APK debug y de release tienen firmas distintas. Si el teléfono ya tiene una versión con otra firma, usar la debug con el mismo ID de app requiere desinstalar la anterior, lo que borra sus datos locales.

=======
>>>>>>> b52f8cd3a07ce06ba9f47ef541bd89aa1a90868e
## Probar la app

1. Guarda un archivo `prueba.srt` con el ejemplo de abajo. Abre SubFlow y pulsa **Agregar archivos**. También puedes abrir el menú **Compartir con** de tu gestor de archivos y elegir SubFlow.
2. Selecciona **ML Kit** e **Inglés** y pulsa **Traducir**. La primera ejecución descarga el modelo. Prueba una segunda traducción sin conexión una vez descargado.
3. Para probar el avance guardado, agrega varios archivos. Durante la traducción, pulsa **Pausar** y luego **Continuar** o **Reanudar pendientes**. Para descartar el archivo actual y su avance, pulsa **Cancelar traducción** y confirma. Los demás archivos del lote siguen en proceso. Usa **Quitar de la cola** para descartar un archivo pendiente o pausado.
4. En **Historial**, abre **Ver y editar** para comparar ambas columnas y corregir la traducción. Pulsa **Exportar** y guarda `prueba.es.srt`. Comprueba que el archivo mantiene la extensión, los tiempos y las etiquetas. **Exportar terminados** guarda los resultados del historial en la carpeta que selecciones.

~~~srt
1
00:00:01,000 --> 00:00:04,000
<i>Hello, how are you?</i>
~~~

La aplicación conserva copias internas para el historial y la reanudación. El límite de importación es de 32 MiB por archivo.

Para quitar una traducción terminada, abre **Historial**, pulsa **Borrar** en esa entrada y confirma. La app elimina su copia interna y conserva los archivos que ya exportaste.

## Modelos opcionales de revisión

En **Modelos**, descarga solo los pesos que quieras usar. La descarga se verifica por tamaño y SHA-256 antes de habilitar el modelo. **Eliminar modelo** borra el archivo descargado de SubFlow y libera ese espacio. Puedes volver a descargarlo más adelante.

| Modelo GGUF | Descarga aproximada | Uso |
| --- | ---: | --- |
| Qwen3 0.6B Q4 | 484 MB | Revisar líneas cortas con contexto |
| Gemma 3 1B IT Q4 | 806 MB | Revisar líneas cortas con contexto |
| Qwen3 1.7B Q4 | 1,28 GB | Revisar líneas cortas con contexto |
| TranslateGemma 4B Q4 | 2,49 GB | Retraducir una línea desde el idioma original |

Desde **Historial → Ver y editar → Editar**, elige un modelo descargado y pulsa **Revisar con contexto** o **Retraducir** debajo del fragmento. **Usar propuesta** carga el texto en el editor. **Guardar** lo aplica. La revisión funciona con llama.cpp en CPU ARM de 64 bits, sin AICore ni clave de API. Los tamaños de la tabla corresponden al almacenamiento de los pesos. El uso de RAM depende del modelo y de la memoria disponible en el teléfono.

## Activar Gemini

1. Crea una clave de la API en Google AI Studio. [Crear clave de Gemini](https://aistudio.google.com/apikey)
2. En SubFlow elige **Gemini**, pega la clave y pulsa **Guardar clave**.
3. Empieza con `gemini-3.1-flash-lite` o indica otro ID disponible en tu proyecto que admita salida estructurada. Las solicitudes se imputan a la cuota del proyecto asociado con la clave. [Documentación de las claves de Gemini](https://ai.google.dev/gemini-api/docs/api-key) · [Ficha de Gemini 3.1 Flash-Lite](https://ai.google.dev/gemini-api/docs/models/gemini-3.1-flash-lite)

Puedes añadir varias claves de Gemini en **Traducir**. Pégalas una por línea o añádelas por separado. Si una devuelve HTTP 429, SubFlow respeta su periodo de espera y prueba otra clave configurada. Las claves del mismo proyecto comparten cuota. El selector incluye modelos de texto predefinidos y admite un ID personalizado. Comprueba la disponibilidad y el plan del modelo en tu proyecto. [Modelos de Gemini](https://aistudio.google.com/docs/models) · [Cuotas de Gemini](https://aistudio.google.com/docs/rate-limits)

**Groq** está disponible como motor experimental. Guarda una clave de Groq y selecciona GPT-OSS 20B o 120B. La app envía el texto y el contexto, y verifica que la respuesta incluya todos los identificadores del lote. Groq ofrece un plan gratuito con límites por organización. [Claves de Groq](https://console.groq.com/keys) · [Cuotas de Groq](https://console.groq.com/docs/rate-limits)

### Diagnóstico de una traducción detenida

Con la APK debug y el teléfono conectado con depuración USB, inicia este comando antes de importar o reanudar el archivo problemático. Cuando se detenga el avance, espera unos momentos, pulsa **Ctrl+C** y comparte `subflow-traduccion.log`.

```powershell
adb logcat -T 1 -v threadtime 'SubFlowTranslate:D' '*:S' | Tee-Object -FilePath subflow-traduccion.log
```

El registro muestra el motor, los grupos y fragmentos del lote, los estados HTTP y los checkpoints. Omite las claves y el contenido de los subtítulos.

## Buscar y descargar subtítulos

1. Abre la pestaña **Buscar**. Introduce título, temporada y episodio. También puedes compartir un video con SubFlow y completar los datos que falten.
2. En **Proveedores**, activa los servicios que quieras usar. AnimeTosho está habilitado inicialmente y su base `https://feed.animetosho.xyz` se actualiza a `https://feed.animetosho.net` cuando el servicio redirige. Activa OpenSubtitles.com y SubDL por separado e introduce sus claves propias. Las claves se guardan cifradas en el dispositivo. [Feed JSON de AnimeTosho](https://feed.animetosho.net/json/v1/caps) · [OpenSubtitles](https://blog.opensubtitles.com/opensubtitles/how-to-build-a-movie-subtitle-finder-cli-with-python-and-the-open-subtitles-api) · [SubDL](https://subdl.com/api-doc)
3. Busca y comprueba el nombre del release. TsukiHime está habilitado inicialmente y ofrece pistas sin cuenta. Se prioriza el español y puedes mostrar pistas forzadas o de carteles con la casilla del buscador. Un fallo de un proveedor aparece junto a los resultados de los demás. [API pública de TsukiHime](https://tsukihime.org/api-docs)
4. Pulsa **Guardar sin traducir** para usar Descargas en Android 10 o posterior. **Elegir ubicación** abre el selector de Android, que también se usa para guardar en Android 8 y 9. **Traducir** añade una pista en otro idioma a la cola. Revisa el idioma y el motor y pulsa el botón de inicio de la cola.

Las descargas XZ y ZIP se abren automáticamente y el resultado se guarda en UTF-8 con el formato detectado. El nombre usa `Serie - S01E04.idioma.ext`. AnimeTosho publica pistas en el detalle del archivo y, para algunos releases de un episodio, en el detalle general. SubFlow lee ambas variantes del JSON y acepta `https://animetosho.net` como alias de la base del feed. El buscador valida los destinos de las redirecciones y aplica límites de 12 MiB a la descarga y de 32 MiB al contenido descomprimido. Las búsquedas exitosas se guardan cinco minutos en memoria. Los proveedores tienen límites independientes y los GET fallidos por cuota o errores transitorios se reintentan con espera.

AnimeTosho y TsukiHime consultan los catálogos del episodio y comprueban títulos alternativos, temporada y número. Las pistas aparecen conforme llegan. Puedes pulsar **Detener búsqueda** para conservar y usar los resultados parciales. Si un proveedor agota su tiempo de espera, sus pistas encontradas siguen disponibles. Si un release está indexado pero no tiene una pista extraída que SubFlow pueda descargar, aparece con ese estado.

### Subtítulos desde el calendario

En **Agenda**, abre un anime y pulsa **Subtítulos** junto al episodio. Confirma la temporada y el episodio que usa la edición y pulsa **Buscar**. **Descargar** guarda la pista en el dispositivo y **Traducir** la añade a la cola con el idioma de origen. **Agenda → Biblioteca** muestra las descargas y el estado de las traducciones iniciadas desde el calendario. Si la fuente publica puntuación, descargas o semillas, SubFlow las etiqueta por separado.

| Proveedor | Acceso y límites |
| --- | --- |
| AnimeTosho | API JSON pública sin clave. Su documentación pública no especifica una cuota numérica. [Documentación](https://animetosho.org/about) |
| TsukiHime | API pública con límite orientativo de unas 200 solicitudes por minuto por IP. [Documentación](https://tsukihime.org/api-docs) |
| OpenSubtitles | Requiere clave de aplicación. El proveedor documenta hasta 20 descargas diarias para cuentas gratuitas autenticadas. La integración actual usa la clave de aplicación y está sujeta a la cuota que devuelva el servidor. [Cuotas](https://opensubtitles.tawk.help/article/about-the-api) |
| SubDL | Requiere clave para buscar. El plan gratuito ofrece 2.000 solicitudes diarias y el endpoint de descarga anónima aplica 300 descargas diarias por IP. [Planes](https://subdl.com/pro) · [API](https://subdl.com/api-doc) |
| Subtitle Cat | Fuente web opcional para pistas SRT disponibles. La búsqueda usa el HTML público. [Sitio](https://www.subtitlecat.com/) |

### Seguimiento automático

Abre **Agenda → anime → Seguir anime**. Ajusta título, temporada y desfase si AniList y el proveedor numeran distinto. Por ejemplo, un desfase de `-12` busca como episodio 1 el episodio 13 de AniList. Si activas la selección automática, elige la carpeta de destino y concede acceso. Con la selección desactivada, SubFlow avisa cuando encuentra una pista para que la elijas tú.

WorkManager revisa los episodios emitidos desde que activaste el seguimiento. La frecuencia mínima es de 15 minutos y Android puede aplazar una revisión. Si todavía no existe una pista o el proveedor falla, vuelve a revisar en el siguiente ciclo. Con traducción automática, primero busca español y, si no hay, guarda el original en inglés y traduce a español con el motor elegido. Si la nube falla, conserva los fragmentos ya guardados. La opción de respaldo usa ML Kit cuando el modelo español ya está descargado.

SubFlow guarda los archivos en `Anime [AniList ID]/Temporada NN` dentro de la carpeta elegida. **Agenda → Biblioteca** muestra el estado y permite abrir los archivos guardados.

Para verificar el buscador sin claves y sin empaquetar una APK, ejecuta en PowerShell con el SDK configurado.

```powershell
.\gradlew.bat :subtitle:test :translation:test :app:testReleaseUnitTest :app:minifyReleaseWithR8
```

## API del parser

~~~kotlin
val subtitle = SubtitleParser.parse(bytes, "episodio.srt")
val cue = subtitle.cues.first()
val segment = cue.text.first()
val output = subtitle.write(mapOf(segment.id to "Hola"))
val outputName = subtitle.outputName("episodio.srt") // episodio.es.srt
~~~

- Acepta SRT, ASS, SSA, WebVTT, SUB de MicroDVD, SBV, TTML/DFXP y LRC. Usa firmas del contenido y la extensión como pista para variantes ambiguas como TTML y DFXP.
- Detecta UTF-8, UTF-16 LE/BE, Windows-1252 y Latin-1. En XML también admite codificaciones declaradas que la plataforma reconoce. Sin BOM ni declaración, la distinción entre codificaciones heredadas es heurística.
- La API entrega los fragmentos de texto editables y los protegidos en orden. Los tiempos, saltos de línea, etiquetas, estilos y metadatos se conservan al exportar. El texto de reemplazo se asigna por ID de fragmento y debe caber en su línea original.
- Una escritura sin cambios devuelve los bytes de entrada. Las traducciones se exportan en UTF-8 y se actualiza la declaración XML si hay una codificación declarada.

## Motores de traducción

- **Opus-MT CPU** admite inglés → español. En la primera preparación descarga aproximadamente 119 MB de pesos int8 y vocabulario, comprueba su tamaño y SHA-256 y los guarda en el almacenamiento interno. La inferencia posterior se realiza en CPU sin conexión. [ONNX Runtime para móviles](https://onnxruntime.ai/docs/tutorials/mobile/) · [Exportación Opus-MT](https://huggingface.co/Xenova/opus-mt-en-es/tree/4b002a4c7edd54a7ced58877258b87f7efd3f892)
- **Gemini** acepta un ID de modelo configurable que admita salida estructurada en `generateContent`. Envía lotes con ID, glosario, tono, género, resumen y una ventana de contexto. Usa traducciones previas ya completadas para ayudar a mantener la terminología. La clave del usuario se guarda mediante `GeminiKeyStore` y se transmite en una cabecera HTTPS. [Salida estructurada de Gemini](https://ai.google.dev/gemini-api/docs/structured-output)
- **ML Kit** admite los idiomas de origen disponibles en su SDK. Descarga los modelos por idioma bajo demanda y puede limitar la descarga a Wi-Fi. La traducción posterior es local. [Traducción ML Kit en Android](https://developers.google.com/ml-kit/language/translation/android)

La canalización agrupa fragmentos contiguos de una oración y devuelve el texto a sus posiciones originales. Gemini recibe lotes de hasta 100 líneas de texto, con cinco líneas de contexto a cada lado y marcadores de posiciones protegidas. ML Kit tiene activada la opción **Usar subtítulos vecinos como contexto**. Intenta traducir el grupo central con un vecino de cada lado y conserva únicamente el texto central. Si los separadores cambian y la app no puede aislar el resultado, traduce el grupo central de forma independiente. Puedes desactivar la opción en **Preferencias de traducción** para comparar. Los motores locales usan una redistribución por palabras para conservar las divisiones. La detección automática de nombres propios es heurística. Para preservar un nombre concreto, inclúyelo en el glosario y actívale la marca de nombre propio.

En **Gemini**, ajusta las solicitudes por minuto según la cuota del proyecto. El valor inicial es 8. Las solicitudes se ejecutan en serie. Si llega un 429, la app respeta el tiempo indicado por el servidor o aplica una espera creciente. Tras dos reintentos por 503, prueba el modelo alternativo configurado. Si persiste un fallo recuperable, el respaldo local configurado continúa desde el último lote guardado. Descarga antes el modelo local para que pueda funcionar sin red. La cola muestra el motivo del cambio y las métricas por archivo. [Límites de la API de Gemini](https://ai.google.dev/gemini-api/docs/rate-limits)

Para verificar esta fase en PowerShell con el SDK y Java configurados, ejecuta `.\gradlew.bat :subtitle:test :translation:test :app:compileReleaseKotlin`. Las pruebas de Gemini simulan las respuestas HTTP y funcionan sin clave.

En Android, crea un motor con `AndroidEngines.create` y llama a `prepare` para notificar el progreso de descarga cuando corresponda. Pasa el documento y el motor a `SubtitleTranslator.translate`. El callback `onCheckpoint` entrega las traducciones nuevas y el progreso de cada lote. Acumula los cambios y pásalos como `completed` al reanudar el mismo archivo con la misma configuración. Para exportar, llama a `document.write(replacements)` y usa `document.outputName(inputName)`.

### Prueba con el modelo Opus-MT real

**Modo local para archivos.** Opus-MT CPU usa búsqueda de tres candidatos. Opus-MT rápido usa el mismo modelo int8, con selección de un solo candidato, caché KV, hasta cuatro hilos y lotes de 12 oraciones ordenadas por longitud. Los lotes agrupan checkpoints y la inferencia ONNX se ejecuta por oración. Ambas opciones comparten los ~119 MB descargados.

TranslateGemma 4B para archivos usa LiteRT-LM con CPU ARM64 en Android 10 o posterior. El catálogo muestra el tamaño y los requisitos. La variante INT4 pesa 2,01 GB y requiere un dispositivo de 8 GB de RAM con 6 GiB libres al cargar. La variante INT8 pesa 3,92 GB y requiere un dispositivo de 12 GB con 8 GiB libres. La descarga comienza al traducir con ese motor, conserva los bytes parciales al pausar y verifica SHA-256 antes de cargar. Puedes borrar ambas variantes desde **Modelos**. Los pesos van fuera de la APK. El binario nativo de LiteRT-LM aporta unos 9,4 MB comprimidos al split ARM64. [Conversión y pesos Android](https://huggingface.co/barakplasma/translategemma-4b-it-android-task-quantized/tree/a45b06a66177e5cbc6d95babe2f89c1df75c0219) · [LiteRT-LM para Kotlin](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.16.1/docs/api/kotlin/getting_started.md)

TranslateGemma envía hasta dos líneas vecinas por lado en una sola ventana. Si los delimitadores se conservan en el orden esperado, guarda solo la parte central. Si se pierden, vuelve a traducir el texto central por separado.

Para medir ambos motores en Android, prepara el mismo SRT de 600 líneas y descarga antes los modelos. Después de terminar cada prueba, usa **Forzar detención** en Ajustes de Android antes de volver a abrir la app. Así el pico de memoria corresponde a un proceso recién iniciado. Importa el archivo, selecciona el motor, desactiva el respaldo y traduce. El trabajo individual muestra el tiempo acumulado, los tokens generados por segundo y el pico RSS del proceso cuando Android permite leerlo. El tiempo incluye la carga del modelo y el procesamiento de subtítulos.

Para repetir el benchmark sintético de Opus-MT en el equipo de desarrollo después de descargar el modelo con los comandos de abajo, ejecuta una vez por modo para tener un proceso de prueba separado.

```powershell
.\gradlew.bat :translation:test --tests '*OpusBenchmarkTest' "-PopusSmokeDirectory=$($modelDirectory.FullName)" -PopusBenchmark=true -PopusBenchmarkMode=greedy
.\gradlew.bat :translation:test --tests '*OpusBenchmarkTest' "-PopusSmokeDirectory=$($modelDirectory.FullName)" -PopusBenchmark=true -PopusBenchmarkMode=beam
```

Los resultados se escriben en `translation/build/test-results/test/TEST-subflow.translation.OpusBenchmarkTest.xml`. Guarda el informe de cada ejecución antes de iniciar la siguiente.

### Resultados medidos en Windows

| Motor | Líneas | Carga | Traducción | Tokens de salida/s | Pico de memoria |
| --- | ---: | ---: | ---: | ---: | ---: |
| Opus-MT rápido | 600 | 1,4 s | 76,6 s | 48,3 | ~1,0 GiB en el proceso compartido |
| Opus-MT tres candidatos | 600 | 0,8 s | 233,1 s | 15,9 | ~1,0 GiB en el proceso compartido |
| TranslateGemma INT4, LiteRT-LM JVM | 3 | 8,2 s | 117,5 s | 1,1 | 5,9 GiB |

Opus-MT ejecutó los dos modos en el mismo proceso con un SRT sintético de 600 líneas. TranslateGemma se probó directamente en el runtime de escritorio con tres fragmentos y extracción del contexto central. Sus tokens incluyen el texto vecino generado que se descarta. Falta medir el archivo completo con TranslateGemma y repetir la comparación en Android. Estas pruebas orientan sobre tiempo y recursos. La calidad en diálogos reales depende del archivo.

En PowerShell, desde la raíz del proyecto, descarga las tres piezas de la revisión fijada y ejecuta la prueba de inferencia en JVM.

~~~powershell
$modelDirectory = New-Item -ItemType Directory -Force .gradle/opus-verification
$modelUrl = "https://huggingface.co/Xenova/opus-mt-en-es/resolve/4b002a4c7edd54a7ced58877258b87f7efd3f892"
curl.exe --fail --location "$modelUrl/tokenizer.json" -o "$($modelDirectory.FullName)/tokenizer.json"
curl.exe --fail --location "$modelUrl/onnx/encoder_model_int8.onnx" -o "$($modelDirectory.FullName)/encoder_model_int8.onnx"
curl.exe --fail --location "$modelUrl/onnx/decoder_model_merged_int8.onnx" -o "$($modelDirectory.FullName)/decoder_model_merged_int8.onnx"
.\gradlew.bat --configure-on-demand "-PopusSmokeDirectory=$($modelDirectory.FullName)" :translation:test
~~~
