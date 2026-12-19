# Geyser-NetherNet-PortMux (MDKPortMux)

[![Modrinth](https://img.shields.io/badge/Modrinth-MDKPortMux-00AF5C?logo=modrinth&logoColor=white)](https://modrinth.com/plugin/mdkportmux)
[![Version: 1.2.0](https://img.shields.io/badge/Version-1.2.0-blue.svg)](#)
[![Status: Beta](https://img.shields.io/badge/Status-Beta%20(Boredom%20Project%20xd)-yellow.svg)](#)
[![Minecraft Bedrock](https://img.shields.io/badge/Minecraft%20Bedrock-1.21.60%2B%20(26.x)-green.svg)](https://geysermc.org)
[![Minecraft Java](https://img.shields.io/badge/Minecraft%20Java-Paper%20%2F%20Purpur%20%2F%20Spigot-blue.svg)](https://papermc.io)
[![Protocol](https://img.shields.io/badge/NetherNet-HTTP%20%26%20HTTPS%2FTLS-orange.svg)](https://github.com/GeyserMC/Geyser)
[![Dual Stack](https://img.shields.io/badge/Network-IPv4%20%26%20IPv6-purple.svg)](#)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support%20MDK-F16061.svg?logo=ko-fi&logoColor=white)](https://ko-fi.com/mdkgameteam)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

> **MDKPortMux v1.2.0** es un **Geyser NetherNet shared port plugin** ligero y **Plug & Play** para **Paper / Purpur / Spigot** diseñado para **usar un solo puerto para Java y Bedrock NetherNet** (1.21.60+ / 26.60+), sin Warden ni proxies externos. Es la **solución bind error puerto Geyser 26.60** definitiva: auto-configura `Geyser-Spigot` en `onLoad()`, soporta **HTTP + HTTPS/TLS** y mantiene **Dual-Stack (IPv4 / IPv6)**.

> ⚠️ **Nota / Warning:** Este plugin está actualmente en **fase BETA**. Lo creamos en un rato libre porque estábamos aburridos y queríamos jugar con nuestros amigos usando el mismo puerto sin tener que bancarnos el rollo de NetherNet y las caídas de Warden xd. ¡Funciona de 10, pero úsalo bajo tu propio criterio y cualquier feedback o issue es bienvenido!
>
> *(This plugin is currently in **BETA**. A lightweight **Geyser NetherNet shared port plugin** coded because we were bored and wanted to share one port between Java and Bedrock without dealing with Warden issues xd. Feedback and PRs are welcome!)*

---

## 📖 Tabla de Contenidos

- [¿Qué problema resuelve y cómo funciona?](#-qué-problema-resuelve-y-cómo-funciona)
- [Novedades y Características (`v1.2.0`)](#-novedades-y-características-v120)
- [Instalación Rápida (Plug & Play)](#-instalación-rápida-plug--play)
- [Guía Completa según tu Red / Hosting](#-guía-completa-según-tu-red--hosting)
  - [Escenario 1: Hosting tradicional / VPS (IPv4 pública)](#escenario-1-hosting-tradicional--vps-ipv4-pública)
  - [Escenario 2: Servidor en casa con CGNAT + Playit.gg (solo IPv4)](#escenario-2-servidor-en-casa-con-cgnat--playitgg-solo-ipv4)
  - [Escenario 3: Híbrido — IPv4 por Playit.gg + IPv6 directo](#escenario-3-híbrido--ipv4-por-playitgg--ipv6-directo)
  - [Escenario 4: Señalización HTTPS/TLS (sin aviso TOFU)](#escenario-4-señalización-httpstls-sin-aviso-tofu)
- [Referencia Completa de Comandos (`/mdkportmux`)](#-referencia-completa-de-comandos-mdkportmux)
- [Configuración de `plugins/MDKPortMux/config.yml`](#-configuración-de-pluginsmdkportmuxconfigyml)
- [Configuración Manual de Referencia para Geyser (`v12+`)](#-configuración-manual-de-referencia-para-geyser-v12)
- [Preguntas Frecuentes y Solución de Problemas (FAQ)](#-preguntas-frecuentes-y-solución-de-problemas-faq)
- [Historial de Cambios (Changelog)](#-historial-de-cambios-changelog)
- [Compilación desde el Código Fuente](#-compilación-desde-el-código-fuente)
- [Apoyar el Proyecto](#-apoyar-el-proyecto--support)
- [Licencia](#-licencia)

---

## ⚡ ¿Qué problema resuelve y cómo funciona?

A partir de **Minecraft Bedrock 1.21.60 (v26.60)**, Mojang reemplazó **RakNet** por **NetherNet**. NetherNet necesita dos cosas en el puerto del servidor:
1. **TCP** para el apretón de manos inicial (señalización HTTP o HTTPS/TLS).
2. **UDP** para el tráfico de juego (WebRTC).

El problema es que **Paper ya ocupa el puerto TCP** (por ejemplo `25565` o `25572`). Si intentas usar el mismo puerto en Geyser, colisionan. Por defecto Geyser recurre a **Warden (`*.wdn.gg`)** o te obliga a usar puertos separados.

### Arquitectura de `MDKPortMux`

**MDKPortMux** se inyecta en el pipeline **Netty** de Paper y enruta cada conexión en menos de un milisegundo:

```text
                       ┌────────────────── PUERTO DEL SERVIDOR (ej. 25572) ──────────────────┐
                       │                                                                     │
Jugador Java ──(TCP)───┼──► MDKPortMux ──► Pipeline nativo de Paper (sin tocar los datos)    │
                       │                                                                     │
Jugador Bedrock ─(TCP)─┼──► MDKPortMux (HTTP / HTTPS) ──► PROXY v1 ──► 127.0.0.1:19132       │
                       │                                                (Geyser Signaling)   │
Jugador Bedrock ─(UDP)─┼─────────────────────────────────────────────► Geyser WebRTC (25572) │
                       └─────────────────────────────────────────────────────────────────────┘
```

> **🔒 Importante sobre el puerto `19132`:**
> El puerto `19132` es **100% interno** (entre `MDKPortMux` y `Geyser` dentro de la misma máquina). **NO** necesitas abrirlo en tu router, **NO** necesitas un túnel hacia `19132`, ni agregarlo en Pterodactyl/firewall. Solo debe estar abierto (TCP + UDP) el puerto principal de tu servidor Java.

---

## 🚀 Novedades y Características (`v1.2.0`)

- ✅ **Auto-Configuración Plug & Play (`onLoad()`):** Se ejecuta **antes** de que `Geyser-Spigot` lea su `config.yml` en memoria. Si Geyser ya existía (o tu host cambió el puerto), lo actualiza y aplica **sin necesitar reinicio**.
- ✅ **Respaldo seguro y preservación de comentarios:** Parchea `Geyser-Spigot/config.yml` sin borrar comentarios, usando escritura atómica (`.tmp` → `config.yml`) y creando un respaldo único `config.yml.mdk-backup`.
- ✅ **Auto-detección de Floodgate:** Si `floodgate-spigot.jar` está instalado y `java.auth-type` está en `online`, lo cambia automáticamente a `floodgate` (**nunca sobreescribe `offline`**).
- ✅ **Detección HTTP y HTTPS/TLS:** Soporta signaling plano (`GET`, `POST`, `OPTIONS`, `HEAD`, `PUT`, `DELETE`) y signaling **HTTPS/TLS** (`ClientHello` `0x16 0x03`) de Geyser para eliminar el aviso *Trust on First Use (TOFU)* en Bedrock.
- ✅ **Protección contra colisión de puertos:** Si tu servidor Java usa justo `19132`, `MDKPortMux` mueve automáticamente el puerto interno de Geyser a `19133`.
- ✅ **HAProxy PROXY Protocol v1 seguro para Dual-Stack:** Desenvuelve direcciones IPv4-mapped (`::ffff:...`), limpia `%scope` en IPv6, evita mezclar familias IPv4/IPv6 y usa `PROXY UNKNOWN` como fallback seguro.
- ✅ **Ping legado de Java (`0xFE`):** Pasa de inmediato al pipeline de Paper sin bloquearse esperando más bytes.
- ✅ **Comando `/mdkportmux` multi-dirección:** Administra una o varias entradas en `advertise-addresses` (`list`, `add`, `remove`, `setip`, `clear`, `status`) con autocompletado por Tab.
- ✅ **Cero fugas de memoria y cierre limpio:** Corrige el ciclo de vida de `ByteBuf` en Netty, limpia dinámicamente handlers extra del pipeline (compatible con Paper 1.20/1.21/26.x y ViaVersion), libera buffers si el destino cierra y desinyecta limpiamente en `onDisable()`.

---

## 📦 Instalación Rápida (Plug & Play)

### 1. Archivos necesarios
Descarga [`MDKPortMux-1.2.0.jar`](releases/MDKPortMux-1.2.0.jar) y colócalo en la carpeta `plugins/`:

```text
plugins/
├── MDKPortMux-1.2.0.jar
├── Geyser-Spigot.jar
└── floodgate-spigot.jar   # opcional, recomendado para entrar sin cuenta Java
```

*(Compatible con Java 21+ y Paper 1.20 / 1.21 / 26.3+ con Java 25.)*

### 2. ¿Qué pasa al arrancar?
* **Primer arranque (Geyser recién instalado):**
  1. `Geyser-Spigot` crea su `config.yml` por defecto.
  2. `MDKPortMux` lo detecta, guarda un respaldo en `config.yml.mdk-backup`, ajusta `webrtc-port`, `auth-type: floodgate` (si hay Floodgate), `haproxy-protocol-whitelisted-ips: ["127.0.0.1", "::1"]` y `stun-discovery: true`.
  3. Verás un aviso en consola pidiéndote reiniciar **una única vez** para que Geyser active los nuevos valores.
* **Siguientes arranques (o cuando ya existía `Geyser-Spigot/config.yml`):**
  * `MDKPortMux` parchea `Geyser-Spigot/config.yml` en `onLoad()` **antes** de que Geyser lo cargue. ¡Cero reinicios extra!
  * Si `advertise-addresses` está vacío, la consola te recuerda que está usando STUN automático y te muestra los comandos `add`, `remove` y `list` por si usas túnel/CGNAT.

---

## 🌐 Guía Completa según tu Red / Hosting

### Escenario 1: Hosting tradicional / VPS (IPv4 pública)
*Aplica a hostings de Minecraft con IPv4 dedicada/compartida y puertos **TCP + UDP** abiertos en el mismo puerto (PebbleHost, Bloom, Apex, Bisect, VPS, etc.).*

- **¿Hay que configurar `advertise-addresses`?** **NO.**
- Deja `advertise-addresses: []` (como viene por defecto).
- `MDKPortMux` configura el puerto WebRTC automáticamente y Geyser usa `stun-discovery: true` para anunciar la IPv4 pública y puerto del host.
- **¡Subes los `.jar`, arrancas y listo!**

---

### Escenario 2: Servidor en casa con CGNAT + Playit.gg (solo IPv4)
*Aplica si tu proveedor de internet tiene CGNAT (no puedes abrir puertos IPv4 en el router) y usas un túnel como Playit.gg.*

1. **En Playit.gg:** crea un túnel de tipo **`TCP + UDP` (`both`)** (⚠️ si es solo TCP, Java entrará pero Bedrock se quedará en *"Localizando servidor"*), apuntando a la IP local y puerto de Paper (ej. `127.0.0.1:25565` o `192.168.x.x:25572`).
2. **Anota la dirección pública del túnel** que te da Playit (ej. `play.tudominio.com:13602`).
3. **Agrégalo en la consola de Minecraft** (no importa que el puerto de Playit sea distinto al local):
   ```text
   mdkportmux add play.tudominio.com:13602
   ```
4. **Reinicia el servidor una vez.** Tanto Java como Bedrock podrán entrar usando `play.tudominio.com:13602`.

---

### Escenario 3: Híbrido — IPv4 por Playit.gg + IPv6 directo
*Ideal si tienes CGNAT en IPv4 pero **sí** tienes IPv6 pública (ej. `mc.tudominio.com` con registro `AAAA` apuntando a tu servidor).*

1. Confirma que tu túnel de Playit (ej. `play.tudominio.com:13602`) sea **`TCP + UDP` (`both`)** hacia tu puerto local (`25572`).
2. Confirma que tu firewall/router permita **TCP + UDP** en el puerto `25572` hacia tu IPv6 (no abras `19132`).
3. Agrega **ambas** direcciones desde la consola:
   ```text
   mdkportmux add play.tudominio.com:13602
   mdkportmux add mc.tudominio.com:25572
   mdkportmux list
   ```
4. **Reinicia el servidor una vez.**

¿Qué ocurre cuando alguien entra?
- **Jugador solo-IPv4:** prueba ambas direcciones y se conecta por `play.tudominio.com:13602` saltando tu CGNAT.
- **Jugador con IPv6:** conecta directo a `mc.tudominio.com:25572` con menor latencia y sin pasar por el túnel.

*(Puedes dejar `dual-stack: false` si `0.0.0.0` ya recibe IPv4+IPv6 en tu entorno Docker/Linux, o poner `dual-stack: true` en `plugins/MDKPortMux/config.yml` si necesitas forzar `bedrock.address: "::"`.)*

---

### Escenario 4: Señalización HTTPS/TLS (sin aviso TOFU)
Si quieres que los clientes de Bedrock no vean el mensaje *"Trust on First Use"* al conectarse por primera vez, configura un certificado TLS en `plugins/Geyser-Spigot/config.yml`:

```yaml
bedrock:
  signaling:
    builtin:
      https:
        certificate: '/ruta/a/fullchain.pem'
        private-key: '/ruta/a/privkey.pem'
```

**No necesitas cambiar nada en `MDKPortMux`:** a partir de la `v1.1.0` detecta automáticamente `ClientHello` TLS (`0x16 0x03`) y lo enruta a Geyser en el mismo puerto compartido.

---

## 💻 Referencia Completa de Comandos (`/mdkportmux`)

**Aliases:** `/portmux`, `/mdkpm`  
**Permiso:** `mdkportmux.admin` (por defecto `op` y consola)

| Comando | Descripción |
|---|---|
| `mdkportmux list` *(aliases: `ips`, `ls`)* | Muestra la lista numerada de `advertise-addresses`, o avisa si está vacía (`usando STUN automatico`). |
| `mdkportmux add <ip-o-dominio>[:puerto]` *(alias: `addip`)* | Agrega una dirección a la lista sin borrar las existentes (evita duplicados). Si omites el puerto, usa el puerto de Java. |
| `mdkportmux remove <ip:puerto \| numero>` *(aliases: `del`, `rm`, `removeip`)* | Elimina una dirección por texto exacto o por su número en la lista (`1`, `2`, ...). Si queda vacía, reactiva `stun-discovery: true`. |
| `mdkportmux setip <ip-o-dominio>[:puerto]` | Reemplaza toda la lista por una única dirección. |
| `mdkportmux clear` *(alias: `clearip`)* | Vacía por completo `advertise-addresses` (`[]`) y reactiva `stun-discovery: true`. |
| `mdkportmux status` | Muestra puerto Java/WebRTC, puerto interno de Geyser, `dual-stack`, HAProxy, HTTP/TLS, `debug` y la lista actual. |
| `mdkportmux help` | Muestra la ayuda rápida de comandos. |

*(Soporta autocompletado con `Tab` y direcciones IPv6 con o sin corchetes, por ejemplo `2001:db8::1` → `[2001:db8::1]:25572`.)*

### Ejemplo de uso en consola
```text
> mdkportmux list
advertise-addresses: vacio (usando STUN automatico)

> mdkportmux add play.tudominio.com:13602
[MDKPortMux] Direccion agregada: play.tudominio.com:13602
advertise-addresses (1):
  1. play.tudominio.com:13602

> mdkportmux add mc.tudominio.com:25572
[MDKPortMux] Direccion agregada: mc.tudominio.com:25572
advertise-addresses (2):
  1. play.tudominio.com:13602
  2. mc.tudominio.com:25572

> mdkportmux remove 1
[MDKPortMux] Direccion eliminada: play.tudominio.com:13602
advertise-addresses (1):
  1. mc.tudominio.com:25572
```

> **Recuerda:** después de modificar `advertise-addresses`, **reinicia el servidor una vez** para que Geyser recargue su configuración de red.

---

## ⚙️ Configuración de `plugins/MDKPortMux/config.yml`

```yaml
# MDKPortMux configuration (plug & play defaults)

geyser:
  # Host interno donde escucha Geyser (no cambiar salvo setups distribuidos)
  host: "127.0.0.1"
  # 0 = detectar automáticamente bedrock.port de Geyser (19132, o 19133 si Java usa 19132)
  port: 0
  # Timeout en milisegundos al conectar con el signaling interno de Geyser
  connect-timeout-ms: 3000

auto-configure-geyser:
  # Auto-configurar plugins/Geyser-Spigot/config.yml para compartir el mismo puerto que Java
  enabled: true
  # Opcional: cambiar bedrock.address de 0.0.0.0 a "::" (si el SO soporta IPv6).
  # En false por defecto para no alterar el bind estándar de Geyser.
  dual-stack: false
  # Lista opcional de direcciones públicas (ej. ["play.tudominio.com:13602", "mc.tudominio.com:25572"]).
  # También puedes gestionarla con /mdkportmux list | add | remove | clear
  # o definir la variable de entorno MDK_PUBLIC_HOST (separada por comas).
  advertise-addresses: []
  # Cambia java.auth-type de "online" a "floodgate" si detecta Floodgate (nunca toca "offline")
  auto-floodgate: true

haproxy:
  # Enviar cabecera HAProxy PROXY Protocol v1 para conservar la IP real del jugador
  enabled: true

detection:
  # Detección de señalización HTTP plana
  http: true
  # Detección de señalización HTTPS/TLS (ClientHello 0x16 0x03)
  tls: true

# Actívalo temporalmente para ver en consola cada conexión HTTP/TLS/Java detectada
debug: false
```

### Variable de entorno `MDK_PUBLIC_HOST` (útil para Pterodactyl / Docker)
Si automatizas servidores con un Egg de Pterodactyl o Docker Compose, puedes pasar una o varias direcciones separadas por comas sin editar ningún YAML:

```env
MDK_PUBLIC_HOST=play.tudominio.com:13602,mc.tudominio.com:25572
```

---

## 🛠️ Configuración Manual de Referencia para Geyser (`v12+`)

Solo necesitas esto si desactivas `auto-configure-geyser.enabled: false`:

```yaml
bedrock:
  address: 0.0.0.0          # o "::" para forzar Dual-Stack IPv4+IPv6
  port: 19132               # puerto INTERNO (no se expone afuera; usa 19133 si Java usa 19132)
  webrtc-port: 25572        # MISMO puerto que server-port en server.properties
  transport: nethernet
  clone-remote-port: false
  signaling:
    mode: builtin
    advertise-addresses: [] # o ["play.tudominio.com:13602", "mc.tudominio.com:25572"]
    stun-discovery: true

java:
  auth-type: floodgate      # si usas Floodgate (o online / offline)

advanced:
  java:
    use-haproxy-protocol: false
  bedrock:
    haproxy-protocol-whitelisted-ips:
      - "127.0.0.1"
      - "::1"
```

---

## ❓ Preguntas Frecuentes y Solución de Problemas (FAQ)

**1. ¿Tengo que abrir o redirigir el puerto `19132`?**  
No. `19132` es exclusivamente interno dentro del mismo servidor. Solo necesitas **TCP + UDP** en el puerto principal de Minecraft Java.

**2. En Bedrock el servidor aparece online (MOTD y jugadores), pero se queda en *"Localizando servidor"* o falla al entrar.**  
El TCP (señalización) está llegando bien, pero falla el **UDP (WebRTC)**. Revisa:
- Que tu hosting, firewall o router tenga abierto **UDP** en el mismo puerto que TCP.
- Si usas **Playit.gg**, que el túnel sea **`TCP + UDP` (`both`)**, no solo `TCP`.
- Si estás detrás de **CGNAT + túnel**, agrega la dirección/puerto del túnel con `mdkportmux add play.tudominio.com:<puerto>` y reinicia.

**3. ¿Puedo usar esto con servidores en modo `offline` (no-premium) o `online`?**  
Sí. `MDKPortMux` detecta Floodgate automáticamente solo cuando `java.auth-type` está en `online`; **nunca** sobreescribe `offline`.

**4. ¿Cómo veo si `MDKPortMux` está detectando y desviando conexiones?**  
Pon `debug: true` en `plugins/MDKPortMux/config.yml` y reinicia. Verás en consola líneas `[Bedrock/HTTP]`, `[Bedrock/TLS]` y `[Java]` por cada conexión entrante.

**5. ¿Dónde quedó mi `config.yml` original de Geyser antes del parcheo?**  
En `plugins/Geyser-Spigot/config.yml.mdk-backup` (creado solo la primera vez que se modifica el archivo).

**6. ¿A qué se refiere el aviso `[Geyser-Spigot] Geyser is configured to expect HAProxy protocol...`?**  
Es completamente normal e informativo: `MDKPortMux` envía las cabeceras HAProxy v1 desde `127.0.0.1`/`::1` para que Geyser y Floodgate vean la IP real de cada jugador de Bedrock.

---

## 📝 Historial de Cambios (Changelog)

### `v1.2.0`
- **Auto-configuración `onLoad()`** para `Geyser-Spigot` (sin reiniciar cuando ya existe config; aviso honesto de 1 reinicio solo en instalaciones nuevas).
- **Nuevo `GeyserConfigPatcher`** sin dependencias, preservando comentarios, con backup `.mdk-backup`, escritura atómica, soporte Geyser `v12+` y legado, y protección ante colisión con puerto `19132`.
- **Comando `/mdkportmux`** (`list`, `add`, `remove`, `setip`, `clear`, `status`, `help`) + tab-complete + variable `MDK_PUBLIC_HOST`.
- **Detección HTTPS/TLS** (`ClientHello` `0x16 0x03`) además de HTTP (`GET `, `POST`, `OPTI`, `HEAD`, `PUT `, `DELE`) y ping legado Java (`0xFE`).
- **Correcciones de estabilidad Netty:** ciclo de vida seguro de `ByteBuf`, limpieza dinámica del pipeline, validación Dual-Stack en HAProxy v1 (IPv4-mapped y `%scope`), `onDisable()` limpio y `config.yml`.
- Opción `auto-configure-geyser.dual-stack` (`false` por defecto para respetar `0.0.0.0`).

### `v1.0.0`
- Lanzamiento inicial beta del multiplexor TCP Java/Bedrock NetherNet.

---

## 🔧 Compilación desde el Código Fuente

Requisitos: Java 21+ (compatible con Paper 26.3 / Java 25).

```bash
# Compilar las clases
javac --release 21 -cp "paper-api.jar:libraries/*" -d bin src/main/java/xyz/mdkgameteam/portmux/*.java
cp src/main/resources/* bin/

# Empaquetar el JAR
jar -cvf MDKPortMux-1.2.0.jar -C bin .
```

---

## 💖 Apoyar el proyecto / Support

Si este plugin te sirvió, te ahorró dolores de cabeza con NetherNet/Warden y te permitió jugar con tus amigos en el mismo puerto, ¡puedes apoyarnos invitándonos un café en **Ko-fi**!

Cualquier aporte nos ayuda muchísimo a seguir manteniendo herramientas de código abierto, optimizando este plugin y produciendo nuevos eventos y series para la comunidad.

[![Support on Ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/mdkgameteam)

* **Enlace directo:** [ko-fi.com/mdkgameteam](https://ko-fi.com/mdkgameteam)

---

## 📄 Licencia

Este proyecto está bajo la licencia [MIT](LICENSE). Libre para usar, modificar y distribuir.  
Creado por **MDK Team** (mdkgameteam@gmail.com).
