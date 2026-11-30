# MiTV: reproductor para Chromecast con Google TV

App propia para Android TV / Google TV. Sirve para ver **TV en vivo, películas y series** desde listas **M3U**, todo manejado con el control remoto.

- Categorías a la izquierda (salen del `group-title` de la lista) y grilla con logos o pósters a la derecha.
- Reproduce HLS (`.m3u8`), DASH (`.mpd`), MP4, MKV y TS con ExoPlayer (Media3).
- Guarda por dónde ibas en películas y episodios y retoma desde ahí.
- Admite varias listas a la vez, una URL por línea en **Ajustes**.
- Trae una lista **demo** con películas libres de Blender y streams HLS de prueba.

## 1. Conseguir el APK

Cada vez que hay un cambio en `main`, GitHub Actions compila la app. Después la publica en **Releases**:

```
https://github.com/rdelbene/MiTV/releases/latest/download/MiTV.apk
```

## 2. Instalarlo en el Chromecast

**Opción fácil, sin computadora:**
1. En el Chromecast, andá a *Configuración → Sistema → Acerca de* y tocá 7 veces *Compilación del SO de Android TV* para activar el modo desarrollador.
2. Instalá **Downloader** (de AFTVnews) desde Google Play.
3. En *Configuración → Apps → Seguridad y restricciones → Fuentes desconocidas*, habilitá **Downloader**.
4. Abrí Downloader, pegá la URL de arriba y tocá **Instalar**.

**Opción con computadora (ADB):**
1. Activá el modo desarrollador y después *Opciones para desarrolladores → Depuración por USB*.
2. Buscá la IP del Chromecast en *Configuración → Red*.
3. Ejecutá:
   ```
   adb connect 192.168.X.X:5555
   adb install -r MiTV.apk
   ```

## 3. Cargar contenido

Entrá en **Ajustes** dentro de la app y pegá la URL de tus listas M3U, una por línea. Para escribir cómodo, usá el teclado del celular desde la app **Google TV**.

Formato de una lista:

```
#EXTM3U
#EXTINF:-1 tvg-logo="https://.../logo.png" group-title="Noticias",Mi canal
https://servidor/canal.m3u8
#EXTINF:-1 tvg-logo="https://.../poster.jpg" group-title="Películas",Mi película
http://192.168.0.10:8080/peliculas/mi-pelicula.mp4
```

**Para tus propias películas y series:** compartí la carpeta por HTTP en tu red y armá un `.m3u` con los links. Para compartirla podés usar, por ejemplo, `python -m http.server` en la PC, o un NAS, Jellyfin o Plex. Agrupá las series con `group-title="Nombre de la serie"`.

> Usá solo fuentes que tengas derecho a ver: tu propio contenido, canales abiertos que se emiten gratis por internet o servicios que pagás y que entregan listas M3U.

## Compilar localmente (opcional)

Abrí la carpeta con Android Studio y elegí *Build → Build APK(s)*. También podés ejecutar `./gradlew assembleDebug`.

## Estructura

```
app/src/main/java/com/mitv/app/
  MainActivity.kt     pantalla principal: categorías y grilla
  PlayerActivity.kt   reproductor (Media3 / ExoPlayer)
  SettingsActivity.kt URLs de las listas
  M3uParser.kt        lector de listas M3U
  Sources.kt          descarga, guardado y posición de reproducción
  Adapters.kt         listas de la interfaz
```
