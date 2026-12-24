# Declaracion en Play Console (Data safety)

Referencia para rellenar Play Console. La politica que ven los usuarios esta en `docs/PRIVACY.md`.

Vale para la 3.0.0 (curso, sincronizacion y tutor). Se envia el dia de la publicacion, no antes.

- **Data collected / Personal info / User IDs**: si, solo si el usuario entra
  con una cuenta (opcional): el identificador que da Google u otro proveedor.
- **Data collected / Audio / Voice or sound recordings**: si, opcional, para "App
  functionality". Dos usos: puntuar la pronunciacion, y hablar con el tutor. Nuestro
  servidor los procesa en memoria y no los guarda, pero los del tutor pasan a OpenRouter y
  a las empresas de los modelos: por eso **no** se marca "processed ephemerally".
- **Data collected / Messages / Other in-app messages**: si, opcional, para "App
  functionality": lo que el usuario escribe al tutor. Tampoco se marca como efimero.
  Si denuncia un texto del tutor, guardamos ese texto, la unidad y el motivo 90 dias, sin
  identificador de quien lo envia.
- **AI-generated content**: la app genera contenido con IA (el tutor). Se denuncia dentro
  de la app, en cada texto del tutor; los avisos se leen en `/admin/tutor-reports`.
- **Data collected / App activity / App interactions**: si, opcional, para "App
  functionality": el progreso del curso y las palabras de repaso, solo si entra con una cuenta.
- **Data collected / App activity**: "Other actions" -> si, opcional (eventos de
  uso, solo tras aceptar las estadisticas).
- **Data collected / Device or other IDs**: si, identificador aleatorio de
  instalacion.
- **Data collected / App info and performance**: "Crash logs" y "Diagnostics"
  -> si, opcional, solo tras aceptar las estadisticas (tipo de error, lugar del
  codigo y pila tecnica de llamadas sin mensajes ni datos del usuario; velocidad
  de la puntuacion, version de Android, movil o tableta).
- **Shared with third parties**: no. Cloudflare y Hostinger actuan como
  encargados del tratamiento, lo que Play no considera compartir.
  **Por confirmar antes de enviarlo:** que las condiciones de OpenRouter lo hagan tambien
  encargado (que trate los datos solo por cuenta nuestra). Si no, audio y mensajes se
  declaran como compartidos.
- **Purchases**: no. El servidor pregunta a Google si el pase es valido y no guarda nada.
- **Encrypted in transit**: si.
- **Data deletion**: boton en Ajustes para borrar la cuenta y los datos, y
  solicitud por email a privacy@glossostudio.com.
