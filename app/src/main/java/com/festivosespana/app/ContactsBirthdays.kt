package com.festivosespana.app

import android.content.Context
import android.provider.ContactsContract
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lee los cumpleaños guardados en los contactos del teléfono.
 * Incluye los contactos de todas las cuentas sincronizadas en el móvil (Google, SIM, WhatsApp...),
 * porque Android los reúne todos en el mismo proveedor de contactos.
 * Todo ocurre en el propio dispositivo: no se envía ningún dato a internet.
 */
object ContactsBirthdays {

    // "1990-05-12", "--05-12" (without year), "19900512", also with a time suffix ("1990-05-12T00:00:00Z")
    private val reIso = Regex("""^(\d{4}|-)-?(\d{2})-?(\d{2})""")
    // "12/05/1990", "12.05.90"
    private val reDmy = Regex("""^(\d{1,2})[/.](\d{1,2})[/.](\d{2,4})$""")

    /** Returns year (null if unknown), month, day. */
    private fun parse(raw: String): Triple<Int?, Int, Int>? {
        reIso.find(raw)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            if (mo in 1..12 && d in 1..31) return Triple(y?.takeIf { it > 1900 }, mo, d)
        }
        reDmy.find(raw)?.let { m ->
            val d = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            var y = m.groupValues[3].toInt()
            if (y < 100) y += if (y > 30) 1900 else 2000
            if (mo in 1..12 && d in 1..31) return Triple(y.takeIf { it > 1900 }, mo, d)
        }
        return null
    }

    fun fetch(ctx: Context): String {
        val result = JSONArray()
        val seen = HashSet<String>()
        val uri = ContactsContract.Data.CONTENT_URI
        val selection = "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.CommonDataKinds.Event.TYPE} = ?"
        val selectionArgs = arrayOf(
            ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString()
        )
        val projection = arrayOf(
            ContactsContract.Data.CONTACT_ID,
            ContactsContract.CommonDataKinds.Event.START_DATE,
            ContactsContract.CommonDataKinds.Event.DISPLAY_NAME
        )

        try {
            ctx.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val dateIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.START_DATE)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Event.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val rawDate = cursor.getString(dateIdx)?.trim() ?: continue
                    val name = cursor.getString(nameIdx) ?: "Contacto"
                    val contactId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val (year, month, day) = parse(rawDate) ?: continue
                    // the same person linked from several accounts appears once
                    if (!seen.add("$contactId|$month|$day")) continue
                    val obj = JSONObject()
                    obj.put("name", name)
                    obj.put("month", month)
                    obj.put("day", day)
                    if (year != null) obj.put("year", year)
                    result.put(obj)
                }
            }
        } catch (e: SecurityException) {
            // Permiso no concedido todavía; se devuelve lista vacía.
        }
        return result.toString()
    }
}
