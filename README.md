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

El flujo **Android APK** corre al abrir o actualizar un pull request, al hacer push a `main` o al iniciarlo manualmente desde **Actions**. Descarga las APK desde el artefacto **subflow-debug-apks** y los informes desde **test-reports**. Para instalar en el Infinix Note 30 con Android ARM de 64 bits, elige `app-arm64-v8a-debug.apk`.

El CI ejecuta las pruebas de parsers y traducción sin descargar modelos. La prueba de inferencia con los pesos de Opus-MT es opcional y puedes ejecutarla con los pasos de la sección correspondiente.

### Configurar una publicación firmada

Si ya distribuiste una versión firmada de SubFlow, conserva su clave para que Android acepte las actualizaciones. Para una primera publicación, puedes crear el keystore fuera del repositorio con JDK 17.

~~~powershell
keytool -genkeypair -keystore "$env:USERPROFILE\subflow-release.p12" -storetype PKCS12 -alias subflow -keyalg RSA -keysize 2048 -validity 10000
~~~

Añade estos cuatro secretos en **Settings → Secrets and variables → Actions → New repository secret**.

| Secreto | Valor |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Contenido del keystore codificado en Base64 |
| `ANDROID_KEYSTORE_PASSWORD` | Contraseña del keystore |
| `ANDROID_KEY_ALIAS` | Alias de la clave, por ejemplo `subflow` |
| `ANDROID_KEY_PASSWORD` | Contraseña de la clave. Con el ejemplo PKCS12, usa la misma del keystore |

Con GitHub CLI autenticado, puedes cargar el archivo como secreto directamente desde PowerShell.

~~~powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\subflow-release.p12")) | gh secret set ANDROID_KEYSTORE_BASE64
~~~

Guarda una copia privada del keystore y sus contraseñas. GitHub Actions usa su token integrado para publicar. La clave de Gemini se configura en cada instalación de SubFlow.

### Publicar una versión

1. Ajusta `versionName` en `app/build.gradle.kts` y aumenta `versionCode` para cada actualización. La primera versión del proyecto usa `0.1.0`.
2. Confirma y sube el commit a `main`. Desde ese commit, crea una etiqueta que coincida con `versionName` y súbela.

~~~powershell
git tag v0.1.0
git push origin v0.1.0
~~~

3. Cuando termine el flujo de la etiqueta, descarga la APK de tu arquitectura y `SHA256SUMS.txt` en **Releases**. El flujo también conserva las APK firmadas en **subflow-signed-apks**. Para verificar una descarga en Windows, ejecuta `Get-FileHash .\SubFlow-v0.1.0-arm64-v8a.apk -Algorithm SHA256` y compara con el archivo de sumas.

Una instalación de depuración usa otro certificado de firma. Android exige el mismo certificado para instalar una actualización sobre una app existente.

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

La aplicación conserva copias internas para el historial y la reanudación. El límite de importación es de 12 MiB por archivo.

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

La canalización agrupa fragmentos contiguos de una oración y devuelve el texto a sus posiciones originales. Gemini recibe los dos grupos vecinos de cada lado y marcadores de posiciones protegidas. ML Kit tiene activada la opción **Usar subtítulos vecinos como contexto**. Intenta traducir el grupo central con un vecino de cada lado y conserva únicamente el texto central. Si los separadores cambian y la app no puede aislar el resultado, traduce el grupo central de forma independiente. Puedes desactivar la opción en **Preferencias de traducción** para comparar. Los motores locales usan una redistribución por palabras para conservar las divisiones. La detección automática de nombres propios es heurística. Para preservar un nombre concreto, inclúyelo en el glosario y actívale la marca de nombre propio.

En Android, crea un motor con `AndroidEngines.create` y llama a `prepare` para notificar el progreso de descarga cuando corresponda. Pasa el documento y el motor a `SubtitleTranslator.translate`. El callback `onCheckpoint` entrega las traducciones nuevas y el progreso de cada lote. Acumula los cambios y pásalos como `completed` al reanudar el mismo archivo con la misma configuración. Para exportar, llama a `document.write(replacements)` y usa `document.outputName(inputName)`.

### Prueba con el modelo Opus-MT real

En PowerShell, desde la raíz del proyecto, descarga las tres piezas de la revisión fijada y ejecuta la prueba de inferencia en JVM.

~~~powershell
$modelDirectory = New-Item -ItemType Directory -Force .gradle/opus-verification
$modelUrl = "https://huggingface.co/Xenova/opus-mt-en-es/resolve/4b002a4c7edd54a7ced58877258b87f7efd3f892"
curl.exe --fail --location "$modelUrl/tokenizer.json" -o "$($modelDirectory.FullName)/tokenizer.json"
curl.exe --fail --location "$modelUrl/onnx/encoder_model_int8.onnx" -o "$($modelDirectory.FullName)/encoder_model_int8.onnx"
curl.exe --fail --location "$modelUrl/onnx/decoder_model_merged_int8.onnx" -o "$($modelDirectory.FullName)/decoder_model_merged_int8.onnx"
.\gradlew.bat --configure-on-demand "-PopusSmokeDirectory=$($modelDirectory.FullName)" :translation:test
~~~
