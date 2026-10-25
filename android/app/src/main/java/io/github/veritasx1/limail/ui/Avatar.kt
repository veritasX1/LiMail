package io.github.veritasx1.limail.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Absenderbilder (card 6a3bf51c) without giving anything away: no logos from the internet (that would tell others whom
 * you write with). Initials in a colour of their own per person; if the user switched on "Kontaktfotos" (and allowed
 * access), the photo from the phone's own contacts.
 */
@Composable
fun Avatar(name: String, address: String, size: Dp, photos: Boolean) {
    val context = LocalContext.current
    var photo by remember(address, photos) { mutableStateOf(if (photos) ContactPhotos.cached(address) else null) }
    if (photos) LaunchedEffect(address) {
        if (photo == null) photo = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ContactPhotos.load(context, address) }
    }
    val p = photo
    if (p != null) Image(p, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape))
    else Box(Modifier.size(size).clip(CircleShape).background(avatarColor(address.ifBlank { name })), contentAlignment = Alignment.Center) {
        // The initials belong to the circle: sized with it, not with the system text size (they would spill out).
        val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        BasicText(initials(name.ifBlank { address }), style = style((size.value * 0.4f) / scale, 600, Color.White))
    }
}

/** A calm colour per person (the same everywhere), from Apple's system palette, slightly muted. */
fun avatarColor(key: String): Color {
    val colors = listOf(0xFF5E8BD8, 0xFF6BAF7B, 0xFFD88B5E, 0xFF9B7BC9, 0xFFC96B8F, 0xFF5EAAB8, 0xFFB8A15E, 0xFF7FA35A)
    val h = key.lowercase().hashCode() * -0x61c88647  // mixed (golden ratio), so similar names still differ
    return Color(colors[Math.floorMod(h ushr 16, colors.size)])
}

/** Photos from the phone's contacts, looked up by e-mail address – only with the user's permission. */
object ContactPhotos {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Any>()  // ImageBitmap, or NONE
    private val NONE = Any()

    fun cached(address: String): ImageBitmap? = cache[address.lowercase()] as? ImageBitmap

    fun load(context: android.content.Context, address: String): ImageBitmap? {
        val key = address.lowercase()
        cache[key]?.let { return it as? ImageBitmap }
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        val bitmap = runCatching {
            val uri = android.net.Uri.withAppendedPath(android.provider.ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI, android.net.Uri.encode(key))
            val contact = context.contentResolver.query(uri, arrayOf(android.provider.ContactsContract.CommonDataKinds.Email.CONTACT_ID), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return@runCatching null
            val contactUri = android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Contacts.CONTENT_URI, contact)
            android.provider.ContactsContract.Contacts.openContactPhotoInputStream(context.contentResolver, contactUri, true)
                ?.use { android.graphics.BitmapFactory.decodeStream(it) }?.asImageBitmap()
        }.getOrNull()
        cache[key] = bitmap ?: NONE
        return bitmap
    }

    fun clear() = cache.clear()
}
