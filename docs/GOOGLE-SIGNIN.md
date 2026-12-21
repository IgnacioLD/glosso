# Entrar con Google (Credential Manager)

Como en Niagara Launcher: el usuario pulsa **Entrar con Google**, Android le
muestra las cuentas de Google que ya tiene en el movil, elige una y entra. Sin
usuario, sin contrasena y sin formularios. It is the way a
learner's profile follows the person, not the phone: on the new phone they sign
in with the same account and the account moves there.

Estado: **la implementacion esta lista; falta la configuracion de Google**
(client id y huellas SHA-1). Sin ella la app oculta "Cambiar de movil" y el
servidor responde `503` en `/v1/auth/google*`; todo lo demas funciona igual.

## Flujo

1. App -> `POST /v1/auth/google/nonce` (con `X-Device-Id`). El servidor devuelve
   un nonce firmado con HMAC (`GLOSSO_ACCOUNT_SECRET`), ligado a ese dispositivo
   y valido 10 minutos. No guarda estado.
2. App -> Credential Manager con `GetGoogleIdOption`
   (`setServerClientId(<client id Web>)`, `setFilterByAuthorizedAccounts(false)`,
   `setAutoSelectEnabled(false)`, `setNonce(nonce)`). Android muestra la hoja de
   cuentas; el usuario elige una. Codigo: `androidApp/.../GoogleSignIn.kt`.
3. App -> `POST /v1/auth/google` con `{"idToken": ...}`. El servidor
   (`NimbusGoogleIdTokenVerifier`) comprueba:
   - firma RS256 con las claves publicas de Google
     (`https://www.googleapis.com/oauth2/v3/certs`, cacheadas y rotadas);
   - `aud` = `GLOSSO_GOOGLE_CLIENT_ID`;
   - `iss` = `accounts.google.com` o `https://accounts.google.com`;
   - `exp` no vencido;
   - `nonce` emitido para **este** `X-Device-Id` y aun fresco: un token filtrado
     solo puede mover la cuenta al dispositivo del nonce, nunca a otro. Conocer
     ese `X-Device-Id` ya equivale a ser ese dispositivo.
4. Primera vez: vincula el `sub` de Google a la cuenta de este movil
   (`glosso.linked_accounts`). En otro movil: la cuenta se mueve alli y lo que
   ese movil tuviera se fusiona. Respuesta: el mismo `MeState` que `/v1/me`.
   `401` = token rechazado; `409` = este movil ya esta vinculado a otra cuenta
   de Google.

## Privacidad

- Solo se pide la **identidad** (ID token OpenID: `sub`). **Ningun** scope de
  Gmail, Drive ni otro servicio; no hay pantalla de consentimiento de permisos.
- El servidor guarda **solo** el `sub` (identificador opaco de Google). No lee,
  registra ni guarda el email, el nombre, la foto ni el token.
- El email se guarda **solo en el propio movil** (`glosso_google_account`) para
  mostrar "Vinculada a ...". Nunca viaja al servidor. Cuando `/v1/me` deja de
  incluir `google` en `linkedAccounts` (la cuenta se fue a otro movil), la app
  lo borra.
- Declarado en la politica de privacidad (4 idiomas) y en Data safety como
  "Personal info / User IDs", opcional.

## Configuracion pendiente (hacerlo una vez)

No hay ningun client id en el repo, a proposito. Se crea en la consola de
Google Cloud del proyecto de Play (o uno nuevo del mismo propietario):

1. **Pantalla de consentimiento OAuth** (Google Auth Platform > Branding):
   tipo *External*, nombre "Glosso", email de soporte, dominio
   `glossostudio.com`, enlace a la politica de privacidad. Scopes: ninguno
   extra (solo `openid`, `email`, `profile`, que no requieren verificacion).
   Publicar en *Production* para que cualquier cuenta pueda entrar.
2. **Client id Web** (Clients > Create client > *Web application*), nombre
   "Glosso server". Es el valor de:
   - servidor: `GLOSSO_GOOGLE_CLIENT_ID` (admite varios separados por coma para
     rotar);
   - app: `glossoGoogleServerClientId` (propiedad Gradle
     `-PglossoGoogleServerClientId=...` o `glosso.googleServerClientId` en
     `local.properties`).
   No es un secreto (va dentro del APK), pero es configuracion del proyecto; no
   hace falta el *client secret* para nada.
3. **Client id Android** (Clients > Create client > *Android*), uno por cada
   firma que tenga que funcionar, con paquete `me.shirobyte42.glosso` y su
   **SHA-1**. No se usa en el codigo; Google lo exige para aceptar la peticion
   desde una app firmada con esa clave:
   - **Play App Signing** (la que firma lo que instala Play): Play Console >
     Test and release > App integrity > App signing key certificate > SHA-1.
   - **Clave de subida / release local** (`keystores/release.jks`), para builds
     firmadas en local y el debug con `-PglossoDebugReleaseSigning=true`:
     `keytool -list -v -keystore keystores/release.jks -alias <alias>` (pide la
     contrasena por teclado; no pasarla con `-storepass`).
   - **Debug** (opcional, solo desarrollo): `./gradlew :androidApp:signingReport`
     y copiar el SHA-1 de `debug`.
4. **Servidor**: anadir `GLOSSO_GOOGLE_CLIENT_ID` y `GLOSSO_ACCOUNT_SECRET` al
   entorno del VPS (ya cableados en `deploy/docker-compose.yml`). El secreto se
   genera con `openssl rand -base64 32` y se guarda con
   `tools/keys/glosso-secret set GLOSSO_ACCOUNT_SECRET` (por stdin); nunca en la
   linea de comandos ni en git. Recrear el contenedor y comprobar en el log:
   `Google sign-in: on`.
5. **App**: compilar con el client id Web. Sin el, el boton no aparece.

## Verificar

- Tests: `./gradlew :server:test` (`GoogleSignInRouteTest`,
  `AccountServiceGoogleTest`, `NimbusGoogleIdTokenVerifierTest`,
  `JdbcAccountStorePostgresTest`) y `./gradlew :androidApp:testPlaystoreDebugUnitTest`
  (`GlossoApiGoogleSignInTest`).
- E2E real (solo con la configuracion hecha): en un emulador con una cuenta de
  Google anadida, Ajustes > Cuenta > Cambiar de movil > Entrar con Google, elegir
  la cuenta -> "Listo...". En otro emulador, lo mismo con la misma cuenta ->
  `GET /v1/me` on the second one lists `google` in `linkedAccounts` and the first
  one becomes a new anonymous user.
- Errores tipicos: `NoCredentialException` / "No hay ninguna cuenta de Google"
  sin cuentas en el movil; `[28444] Developer console is not set up correctly`
  si falta el client id Android con el SHA-1 de la firma instalada, o el
  `serverClientId` no es el de tipo Web.

## Sesiones y progreso en todos los dispositivos

Entrar (con cualquier proveedor) devuelve ademas una **sesion**: un token
aleatorio que el dispositivo guarda y manda como `Authorization: Bearer` solo en
`/v1/me`, `/v1/sync`, `/v1/session` y `DELETE /v1/account`. El servidor guarda
solo su SHA-256 (`glosso.account_sessions`). Varios dispositivos tienen una
sesion cada uno sobre la misma cuenta, asi que entrar en el movil nuevo ya no
saca al viejo.

- `GET /v1/sync` -> `{"records":{"<nombre>":{"version":N,"body":"..."}}}`.
- `POST /v1/sync` con `{"records":{"<nombre>":{"base":N,"body":"..."}}}` ->
  `{"versions":{...},"conflicts":{...}}`. Un registro solo se escribe si su
  version sigue siendo `base` (0 = no existia); si no, vuelve en `conflicts`
  con lo que hay y la app fusiona y reintenta.
- El servidor no entiende los cuerpos: la fusion es de las apps
  (`shared/.../course/CourseProgress.kt`, `CourseReview.kt`,
  `sync/CourseRecords.kt`). Registros de hoy: `course.progress` y
  `course.review.<idioma>`. Un formato que una app antigua no sabria fusionar
  lleva un nombre nuevo; los nombres que una app no conoce no los toca.
- Limites: 256 KB por registro, 16 registros por peticion, 64 por cuenta.
- `DELETE /v1/session` cierra la sesion de ese dispositivo y lo deja anonimo.
  `DELETE /v1/account` con sesion borra la cuenta entera: vinculos, sesiones y
  registros (cascada desde `glosso.users`).
- Sin PostgreSQL (`GLOSSO_DB_URL`) no hay cuentas ni sync: `/v1/sync` responde
  503 y la app se comporta como sin sincronizacion. Contra un servidor anterior
  (404) hace lo mismo, en silencio.

## Entrar en el navegador (OpenID Connect)

Para quien no tiene o no quiere usar la hoja de cuentas de Google: la version de
F-Droid, iOS y la web. La app no lleva ninguna libreria del proveedor: abre el
navegador del sistema y el servidor hace de cliente OpenID Connect (codigo de
autorizacion con PKCE y nonce). Sirve cualquier proveedor que publique
`/.well-known/openid-configuration`.

1. App -> `POST /v1/auth/oidc/<id>/start` con `{"challenge","returnTo"}`: el
   S256 de un verificador que solo tiene ese dispositivo. Respuesta: la URL del
   proveedor, que la app abre en el navegador.
2. El proveedor devuelve al navegador a `<GLOSSO_PUBLIC_URL>/v1/auth/oidc/<id>/callback`.
   El servidor canjea el codigo, verifica el ID token (firma, `iss`, `aud`,
   `exp`, `nonce`) y se queda solo con `sub`.
3. El navegador vuelve a la app (`me.shirobyte42.glosso:/signin?code=...`, o la
   pagina de la web app) con un codigo de un solo uso.
4. App -> `POST /v1/auth/oidc/finish` con `{"code","verifier"}`. Solo responde
   al dispositivo que empezo y tiene el verificador: un enlace enviado a otra
   persona no inicia sesion en ningun sitio.

Configuracion (una vez por proveedor):

- `GLOSSO_PUBLIC_URL=https://api.glossostudio.com`.
- `GLOSSO_OIDC_PROVIDERS`: un array JSON, por ejemplo
  `[{"id":"google","name":"Google","issuer":"https://accounts.google.com","clientId":"...","clientSecret":"..."}]`.
  `id` es lo que se guarda en `linked_accounts.provider` (con `google` es la
  misma cuenta que la hoja de Android); `name` va en el boton; `scope` es
  `openid` salvo que se indique otro.
- En la consola del proveedor: un cliente de tipo web con la URI de redireccion
  `<GLOSSO_PUBLIC_URL>/v1/auth/oidc/<id>/callback`. Para Google es el mismo
  cliente Web de arriba, ahora tambien con su *client secret*.
- La web app debe estar en `GLOSSO_CORS_ORIGINS`: solo se vuelve a sus paginas
  o al esquema de la app (`GLOSSO_SIGNIN_RETURNS` anade otros, para un fork con
  otro id de aplicacion).
- Apple: su `clientSecret` es un JWT firmado que caduca como mucho a los seis
  meses; hay que regenerarlo. No se ha probado contra Apple.

Tests: `SyncRouteTest` (servidor, con un proveedor OpenID Connect local),
`SyncEngineTest` y `CourseMergeTest` (app).

## Verificar el progreso entre dispositivos

Sin produccion y sin un proveedor real: una base de datos de usar y tirar, un
proveedor OpenID Connect local y el servidor de este arbol.

```sh
initdb -D /tmp/glosso-pg -U postgres --auth=trust && pg_ctl -D /tmp/glosso-pg -o "-p 54329" start
openssl genrsa -out /tmp/op.pem 2048 && python3 tools/sync-e2e/fake_oidc_provider.py 8097 /tmp/op.pem &
PORT=8095 GLOSSO_ASSETS_DIR=/tmp/glosso-assets GLOSSO_CORS_ORIGINS=http://localhost:8096 \
  GLOSSO_DB_URL=jdbc:postgresql://localhost:54329/postgres GLOSSO_DB_USER=postgres \
  GLOSSO_PUBLIC_URL=http://localhost:8095 \
  GLOSSO_OIDC_PROVIDERS='[{"id":"testid","name":"Test ID","issuer":"http://localhost:8097","clientId":"glosso-e2e","clientSecret":"e2e-secret"}]' \
  ./gradlew :server:run
GLOSSO_SYNC_E2E=http://localhost:8095 ./gradlew :androidApp:testFdroidDebugUnitTest --tests '*SyncEndToEndTest'
```

`SyncEndToEndTest` son dos instalaciones y un extrano con el cliente, el motor
de sync y las fusiones de la app: entrar, progreso en una que aparece en la
otra, uso alterno, cambios sin conexion en las dos, cerrar sesion y borrar la
cuenta. Tarda algo mas de un minuto porque respeta el limite de 10 llamadas de
cuenta por minuto. La web app (`docs/WEB.md`) contra ese mismo servidor permite
verlo en pantalla: Ajustes > Cuenta.
