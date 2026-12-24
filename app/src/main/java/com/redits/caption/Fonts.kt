package com.redits.caption

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class FontInfo(val id: String, val label: String, val variable: Boolean = false)

object Fonts {
    /** TikTok Sans is TikTok's own caption font; the rest are open fonts close to the Edits and Instagram styles. */
    val bundled = listOf(
        FontInfo("TikTokSans", "Classic", true),
        FontInfo("Figtree", "Modern", true),
        FontInfo("InstrumentSans", "Clean", true),
        FontInfo("Montserrat", "Montserrat", true),
        FontInfo("Poppins", "Poppins"),
        FontInfo("BarlowCondensed", "Strong"),
        FontInfo("Anton", "Meme"),
        FontInfo("BebasNeue", "Bebas"),
        FontInfo("Oswald", "Squeeze", true),
        FontInfo("InstrumentSerif", "Editor"),
        FontInfo("PlayfairDisplay", "Elegant", true),
        FontInfo("EBGaramond", "Literature", true),
        FontInfo("AbrilFatface", "Poster"),
        FontInfo("CourierPrime", "Typewriter"),
        FontInfo("SpecialElite", "Vintage"),
        FontInfo("Pacifico", "Neon"),
        FontInfo("Caveat", "Handwriting", true),
        FontInfo("PermanentMarker", "Marker"),
        FontInfo("MrsSaintDelafield", "Signature"),
        FontInfo("Chango", "Bubble"),
        FontInfo("LuckiestGuy", "Comic"),
        FontInfo("Bungee", "Bungee"),
        FontInfo("Limelight", "Deco"),
        FontInfo("PressStart2P", "Pixel"),
    )

    private lateinit var app: Context
    private val cache = ConcurrentHashMap<String, Typeface>()
    private val dir get() = File(app.filesDir, "fonts").apply { mkdirs() }

    fun init(context: Context) { app = context.applicationContext }

    fun all(): List<FontInfo> =
        dir.listFiles().orEmpty().sortedBy { it.name }.map { FontInfo(it.name, it.nameWithoutExtension, true) } + bundled

    /** False for an imported font this phone does not have, as in a project made before the app was reinstalled. */
    fun has(id: String) = bundled.any { it.id == id } || File(dir, File(id).name).isFile

    private val variable = ConcurrentHashMap<String, Boolean>()

    /** Whether the font has other weights. Imported ones are asked by measuring. */
    fun bends(id: String): Boolean = bundled.find { it.id == id }?.variable ?: variable.getOrPut(id) {
        fun width(w: Int) = Paint().apply { typeface = typeface(id, w); textSize = 100f }.measureText("Hamburgefonts")
        width(400) != width(900)
    }

    /** A missing font shows as the default one. */
    fun typeface(id: String, weight: Int): Typeface = cache.getOrPut("$id:$weight") {
        val axis = "'wght' ${weight.coerceIn(100, 1000)}"
        val user = File(dir, File(id).name)
        val face = runCatching {
            if (user.isFile) Typeface.Builder(user).setFontVariationSettings(axis).build()
            else Typeface.Builder(app.assets, "fonts/$id.ttf").setFontVariationSettings(axis).build()
        }.getOrNull()
        face ?: if (id == bundled[0].id) Typeface.DEFAULT_BOLD else Typeface.Builder(app.assets, "fonts/${bundled[0].id}.ttf").setFontVariationSettings(axis).build()
    }

    /** Copies a TTF/OTF into the app. Returns null when the file is not a usable font. */
    fun import(uri: Uri): FontInfo? {
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Font.ttf"
        val file = File(dir, File(name).name)
        app.contentResolver.openInputStream(uri)?.use { i -> file.outputStream().use(i::copyTo) } ?: return null
        val ok = runCatching { Typeface.Builder(file).build() }.getOrNull() != null
        if (!ok) { file.delete(); return null }
        cache.keys.removeAll { it.startsWith("${file.name}:") }
        variable -= file.name
        return FontInfo(file.name, file.nameWithoutExtension, true)
    }
}
