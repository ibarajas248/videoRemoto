# Video Kiosco Android – Reproducción Local + Sincronización por Red

Aplicación Android en **modo kiosco** para reproducción de videos en pantallas distribuidas en red local (LAN), con control centralizado de audio por pantalla, soporte de **modo TODOS**, descarga automática de videos desde servidor web y **fallback a reproducción local sin conexión**.

Desarrollado por **Iván Barajas Hurtado**  


---

##  Funcionalidades Principales

- Reproducción de videos `.mp4` con **ExoPlayer**  
-  Descarga automática de videos desde servidor HTTP
-  Reproducción **100% local** para evitar saturar el servidor  
- Detección automática del servidor en la red  
- Ingreso manual de IP en caso de fallo  
- Control remoto de audio por pantalla mediante `get_pantalla.php`  
- **Modo TODOS (pantalla 9)** con:
- Activación progresiva en 2 minutos  
- Fade-in de volumen  
- Auto-salida después de 2 minutos  
- Inmunidad de reingreso durante 10 segundos  

- Cambiador automático de pantalla cada 30 segundos  
- Modo kiosco sin barras de sistema  
- Soporte para búsqueda de videos en **USB externo**  
- Fallback completo en caso de que el servidor no esté disponible  

---

##  Lógica General de Funcionamiento

1. La app busca automáticamente el servidor en la subred:
192.168.0.1 - 192.168.0.100
   
2. Si no lo encuentra:
  - Solicita IP manual  
3. Si el servidor responde:
  - Descarga todos los `.mp4`  
  - Los almacena localmente  
  - Inicia reproducción desde almacenamiento interno  
4. Si no hay servidor:
- Reproduce solo si hay videos locales almacenados  

5. Cada 3 segundos consulta: http://IP_SERVIDOR/get_pantalla.php

6. Según el valor recibido:
- Activa sonido solo en la pantalla correspondiente  
- Silencia las demás  
- Si recibe `9`: entra en **modo TODOS**  

---

##  Estructura del Servidor

El servidor debe exponer una carpeta pública con videos:

http://IP_SERVIDOR:8080/Carpeta_video/


Y debe tener los siguientes endpoints PHP:

| Archivo             | Descripción                           |
|---------------------|---------------------------------------|
| `get_pantalla.php`  | Devuelve el número de pantalla activa |
| `update_acceso.php` | Permite actualizar el valor remoto    |

### Ejemplo de respuesta de `get_pantalla.php`

```json
{
  "valor": "6"
}
```
---- 
## Requisitos del Sistema
- Android 8.0 o superior
- Dispositivo tipo TV Box / Tablet / Android TV
- Conexión a red WiFi local
- Servidor web con PHP 7+


##  Instalación
1. Clonar el repositorio
2. Abrir en Android Studio
3. Conectar el dispositivo
4. Compilar e instalar el APK


## Configuración Inicial
Modificar en `VideoActivity.java`:

- SUBRED
- PUERTO
- PATH_VIDEOS
- numeroPantalla

##  Almacenamiento Local
Los videos se guardan en:
Android/data/com.ivanbarajastech.video/files/videos_kiosco/


## Permisos
INTERNET  
ACCESS_WIFI_STATE  
CHANGE_WIFI_STATE  
READ_EXTERNAL_STORAGE  
WRITE_EXTERNAL_STORAGE  


---

##  Instalación de la Base de Datos y la API

Este sistema requiere un **servidor web con PHP y una base de datos MySQL** para el control remoto de pantallas y audio.

###  Requisitos del Servidor
- Apache o Nginx
- PHP 7.0 o superior
- MySQL o MariaDB
- Servidor en la **misma red local** que las pantallas
- Puerto abierto (por defecto: `8080`)

---

###  Instalación de la Base de Datos

1. Crear una base de datos en MySQL:
```sql
CREATE DATABASE kiosco_video;
USE kiosco_video;
```

## Tecnologías Utilizadas
- Java
- Android SDK
- ExoPlayer
- Volley
- JSoup
- PHP



