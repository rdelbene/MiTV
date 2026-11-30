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

## 3. Cargar contenido: "Mis listas"

En la app entrá a **Mis listas**. Desde ahí podés:
- **Cargar desde el celular**: arriba aparece una dirección, por ejemplo `http://192.168.0.20:8080`. Abrila en el celular, conectado a la misma WiFi, y agregá URLs o subí archivos `.m3u`.
- **Listas sugeridas**: agregás canales de Argentina, canales en español o canales del mundo con un clic.
- **Agregar URL** o **Importar archivo** directamente en el equipo.
- Seleccionar una lista para **activarla o desactivarla, editarla, subirla o borrarla**.

## 4. Cómo se usa

| Dónde | Tecla | Qué hace |
|---|---|---|
| Inicio | 📺 TV / 🎬 Pelis y series | Cambia entre canales y contenido a pedido |
| Grilla | OK | Canal: lo abre. Película o serie: seguir, empezar de nuevo o favorito |
| Grilla | Mantener OK | Agrega o quita de favoritos |
| Viendo un canal | ▲ ▼ o CH+ CH− | Cambia de canal sin salir |
| Viendo un canal | OK | Lista lateral de canales (mantener OK = favorito) |
| Viendo un canal | ◀ ▶ | Info del canal: qué están dando y qué sigue |
| Viendo una serie | CH+ CH− | Episodio siguiente o anterior (al terminar pasa solo al siguiente) |

- **Buscadores** separados para canales y para películas y series.
- **Guía de canales**: programa actual y siguiente de cada canal. Viene cargada una guía gratuita de canales argentinos (epgshare01). También se usa la que traiga cada lista y las que agregues en *Mis listas → Guía EPG*.
- **Películas y series clásicas gratis**: en *Mis listas → Listas sugeridas* elegí "Películas y series clásicas (Internet Archive)". Trae cine negro, ciencia ficción y terror, comedias, cine mudo, dibujos animados y series de TV de dominio público.
- **Sin duplicados**: si el mismo canal aparece en varias listas, se muestra una sola vez y las otras señales quedan de respaldo si la principal se cae.
- Si una lista se clasifica mal (por ejemplo, canales que aparecen como películas), en *Mis listas* elegí la lista → **Tipo de contenido**.

## 5. Actualizaciones

Todas las versiones se firman con la misma clave, así que se instalan **encima** de la anterior sin borrar tus listas. La app avisa sola cuando hay una versión nueva y también podés usar el botón **Buscar actualización**.

La clave de firma está guardada como *secret* del repo (`KEYSTORE_B64` y `KEYSTORE_PASSWORD`). Si se pierde, la próxima versión no se va a poder instalar encima.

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
  PlaylistsActivity.kt "Mis listas": administrar listas
  ImportServer.kt     página web para cargar listas desde el celular
  Updater.kt          busca e instala actualizaciones desde GitHub
  M3uParser.kt        lector de listas M3U
  Sources.kt          listas guardadas, descarga y posición de reproducción
  Adapters.kt         listas de la interfaz
```
