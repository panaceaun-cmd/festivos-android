# Súper Calendario Español — app nativa de Android

Aplicación 100% nativa: todo el contenido vive dentro del propio .aab
(assets/index.html + datos de festivos). No usa internet, no depende de
ningún dominio ni servidor. Los recordatorios se disparan con AlarmManager,
el sistema de alarmas del propio Android — siguen funcionando aunque la
app esté cerrada o el teléfono se reinicie.

## Cómo obtener el .aab listo para subir a Google Play (sin instalar nada)

### 1. Sube este proyecto a un repositorio de GitHub
Crea un repositorio nuevo (puede ser privado) y sube todos estos archivos
tal cual están.

### 2. Genera tu keystore de firma (una sola vez)
Necesitas Java instalado en tu ordenador solo para este paso puntual
(`keytool` viene incluido con cualquier JDK). En una terminal:

```
keytool -genkeypair -v -keystore release.keystore -alias festivos -keyalg RSA -keysize 2048 -validity 10000
```

Te pedirá una contraseña del keystore y una contraseña de la clave —
guárdalas bien, las necesitarás siempre que quieras actualizar la app.

### 3. Añade el keystore como "Secret" en GitHub
En tu repositorio: **Settings → Secrets and variables → Actions → New repository secret**.
Crea estos 4 secrets:

- `KEYSTORE_BASE64` → el contenido de `release.keystore` codificado en base64.
  En Mac/Linux: `base64 -i release.keystore | pbcopy` (o `xclip` en Linux).
  En Windows (PowerShell): `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.keystore")) | Set-Clipboard`
- `KEYSTORE_PASSWORD` → la contraseña del keystore
- `KEY_ALIAS` → `festivos` (o el alias que hayas usado)
- `KEY_PASSWORD` → la contraseña de la clave

### 4. Ejecuta la compilación
Pestaña **Actions** de tu repositorio → workflow "Build APK and AAB" →
**Run workflow**. Tarda 2-4 minutos.

### 5. Descarga el .aab
Al terminar, entra en la ejecución completada → sección **Artifacts** →
descarga `festivos-AAB-para-Google-Play`. Dentro está `app-release.aab`,
listo para subirlo directamente a Play Console (Producción/Cierre de
pruebas), igual que hiciste con CHESS 2 DOUBLE.

## Alternativa: compilar en tu propio ordenador con Android Studio
Si prefieres no usar GitHub Actions, abre esta carpeta directamente en
Android Studio (Open → selecciona la carpeta `festivos-android`),
espera a que sincronice Gradle, y usa **Build → Generate Signed Bundle / APK**.

## Antes de publicar — cosas a revisar
- **`applicationId`** en `app/build.gradle.kts` (`com.festivosespana.app`):
  cámbialo por algo único tuyo si quieres tu propio namespace.
- **Icono**: adaptativo, con fondo blanco y márgenes de seguridad para no recortarse en ningún lanzador.
- **Nombre de la app**: en `app/src/main/res/values/strings.xml`.

## Política de privacidad (obligatoria en Google Play)
Como la app pide permiso de Contactos, Play Console exige una URL pública de
política de privacidad — sin ella, Google rechaza la publicación. Ya tienes
una lista para usar:

**https://claude.ai/artifact/RobbkhUattZRSMPkB957yh**

Pégala en Play Console → **Presencia en la tienda → Página principal de la
ficha de Play Store → Política de privacidad**, y también en
**Política del programa de apps → Seguridad de los datos** al declarar el
uso de Contactos (marca "no se comparte con terceros", "solo en el
dispositivo", "el usuario puede solicitar que se borren los datos" ya que
todo vive en `localStorage`/SharedPreferences del propio teléfono).

## Textos para la ficha de la tienda
Ya redactados y listos para copiar/pegar en `STORE_LISTING.md`: nombre,
descripción breve y descripción completa.

## Sync phone <-> computer (no services)
Settings -> "Sync": "Create sync file" makes a small JSON file (reminders, plans, birthdays) and opens the share sheet
(Android: FileProvider, see `MainActivity.shareSyncFile`; iPhone: Web Share; Windows/browser: download). "Load sync file" merges
a file from the other device (Android: `MainActivity.syncFileLauncher`). The same data can be copied as a text code.
