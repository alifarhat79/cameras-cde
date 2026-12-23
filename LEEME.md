# Cameras CDE

App para TV (y celular o tablet) que muestra en vivo las 6 cámaras de la frontera
(Ponte da Amizade, Ponte da Integração y Ponte Tancredo Neves): en horizontal en grilla de 3x2,
en vertical una debajo de otra.

## Instalar

1. Desinstalar la app vieja **Cameras Monitor** (si está instalada).
2. Pasar **`Cameras CDE.apk`** al TV Box o al celular (pendrive, Drive o cable) e instalarlo.
   Si Android pregunta, permitir "instalar apps de origen desconocido".

## Uso

| Control remoto | Qué hace |
|---|---|
| Flechas | Elegir cámara (marco celeste) |
| OK | Ver la cámara en grande |
| En grande: ← → | Cámara anterior / siguiente |
| Números 1 a 6 | Abrir esa cámara directo |
| Atrás | Volver a la grilla (desde la grilla, sale) |

Con el dedo: tocar una cámara la abre en grande; Atrás vuelve.
En grande se puede tocar **Som** para escuchar el sonido.

**Modo rotación (TV)**: muchas TV sólo pueden reproducir 2 videos a la vez
(el Mi TV MSSP3, por ejemplo); con 6 juntos, 5 se congelan. En esos aparatos la
app entra sola en rotación: una cámara a pantalla completa por 30 segundos y
pasa a la siguiente.

| Control en rotación | Qué hace |
|---|---|
| ← → (o canal +/−) | Cámara anterior / siguiente |
| OK | Detener la rotación en esta cámara / seguir |
| Números 1 a 6 | Ir a esa cámara |
| Mantener OK (o 0 / Menú) | Cambiar entre rotación y grilla de 6 (queda guardado) |
| Atrás | Salir |

**Instalar en otra TV**: en la app Downloader escribir el código **7574842**
(baja siempre la última versión).

**Actualización automática**: unos 20 segundos después de abrir (y después
cada 6 horas) la app se fija en GitHub si hay una versión nueva. Si la hay,
aparece "Hay una versión nueva" → **Actualizar**. La primera vez Android pide
permitir "instalar apps desconocidas" para Cameras CDE: activarlo y volver con
Atrás. Después se confirma la instalación con OK.

**Verificación de seguridad**: el sitio usa Cloudflare. Al abrir, la primera
cámara hace la verificación (puede tardar alrededor de un minuto en una TV) y
las demás arrancan después con ese permiso.

**Tela cheia**: si tocás "Tela cheia", el video ocupa toda la pantalla.
Para volver a los cuadros: **Atrás**, **OK** en el control remoto, o el
botón **✕ Volver** arriba a la derecha.

En celular o tablet funciona **horizontal y vertical** (sigue el giro de la pantalla,
salvo que esté bloqueado). En vertical las cámaras quedan una debajo de otra.

## Por qué la vieja dejó de andar

El proveedor del video (kingcast) ahora solo deja ver las cámaras dentro de su
sitio oficial, **Portal da Cidade Foz**. La app vieja usaba links directos al reproductor
y ahora el servidor responde "Esta câmera só pode ser exibida no site oficial".

La nueva abre la página oficial de cada cámara y deja visible solo el reproductor.

## Se arregla sola

- Al abrir, las cámaras aparecen de a una (una cada 4 segundos): abrir las 6 juntas
  gastaba tanta memoria que Android cerraba la app. Tarda unos 25 segundos en verse todo.
- No descarga la publicidad ni las estadísticas de la página (Google Ads, Facebook, etc.):
  es lo que más memoria gasta. El reproductor de la cámara no se toca.
- Si una cámara no aparece en 45 segundos, la recarga.
- Si se corta internet, muestra "Sin conexión" y reintenta cada 15 segundos; cuando vuelve internet, recarga enseguida.
- Cada 45 minutos recarga cada cámara, por si el video se quedó trabado.
- Si el navegador interno se cae (pasa en TV Box con poca memoria), lo vuelve a crear, de a una cámara.
- La pantalla no se apaga mientras la app está abierta.

## Cambiar las cámaras

En `codigo/app/src/main/java/com/cataratas/camerascde/Camaras.kt` está la lista.
Hay 6 cámaras, todas activas. Para sacar una (por ejemplo, si el TV Box anda lento),
agregarle `, activa = false` al final de su línea. Con 4 o menos, la grilla horizontal pasa a 2x2.
Esas 6 son todas las que hay en vivo de la zona: las de otros sitios (Windy, etc.)
son fotos cada tanto o repiten esta misma señal. Todas las cámaras: https://foz.portaldacidade.com/cameras-ao-vivo

Después, compilar de nuevo (abajo).

## Compilar

Desde la carpeta `codigo`, con el Java de Android Studio:

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat assembleRelease
```

El APK sale en `codigo\app\build\outputs\apk\release\app-release.apk`.

La firma está en `codigo\firma\` y su contraseña en `codigo\keystore.properties`.
**No borrarlas:** sin ellas, las versiones nuevas no se pueden instalar encima de esta.
