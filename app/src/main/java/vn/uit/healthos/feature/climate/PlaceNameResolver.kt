package vn.uit.healthos.feature.climate

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.resume

/** Names the area around a coordinate with the phone's own geocoder. */
class PlaceNameResolver @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    /** Null when the phone has no geocoder, it knows no name, or it never answers. */
    suspend fun nameOf(latitude: Double, longitude: Double): String? {
        if (!Geocoder.isPresent()) return null
        val address = withTimeoutOrNull(TIMEOUT_MS) { firstAddress(latitude, longitude) } ?: return null
        return placeLabel(address.subAdminArea ?: address.locality, address.adminArea)
    }

    private suspend fun firstAddress(latitude: Double, longitude: Double): Address? {
        val geocoder = Geocoder(context, Locale.forLanguageTag("vi-VN"))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            return runInterruptible(Dispatchers.IO) {
                runCatching { geocoder.getFromLocation(latitude, longitude, 1) }.getOrNull()?.firstOrNull()
            }
        }
        return suspendCancellableCoroutine { cont ->
            geocoder.getFromLocation(
                latitude,
                longitude,
                1,
                object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) = cont.resume(addresses.firstOrNull())
                    override fun onError(errorMessage: String?) = cont.resume(null)
                },
            )
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}

/**
 * Asks up to [attempts] times until [ask] gives a name. Geocoders that call a distant server (HyperOS uses Xiaomi's
 * own) often fail once and answer the next time.
 */
internal suspend fun retryForName(attempts: Int = 4, pauseMs: Long = 2_000L, ask: suspend () -> String?): String? {
    repeat(attempts) { attempt ->
        if (attempt > 0) delay(pauseMs)
        ask()?.let { return it }
    }
    return null
}

/**
 * "Thủ Đức, TP. Hồ Chí Minh": the district or town, then the province. Nothing finer, because the coordinates are
 * rounded to about 1.1 km and could name a neighbouring ward.
 */
internal fun placeLabel(district: String?, province: String?): String? =
    listOfNotNull(district, province)
        .map(::vietnameseName)
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(", ")
        .ifEmpty { null }

/** Some phones answer without diacritics ("Thanh Pho Ho Chi Minh"), so known provinces get their proper name back. */
private fun vietnameseName(raw: String): String {
    val name = raw.trim()
    val key = foldedKey(name).removePrefix("thanhpho").removePrefix("tinh").removeSuffix("city").removeSuffix("province")
    return PROVINCES_BY_KEY[key] ?: name.replaceFirst(Regex("^Thành phố "), "TP. ")
}

private fun foldedKey(name: String): String =
    Normalizer.normalize(name.lowercase(Locale.ROOT).replace('đ', 'd'), Normalizer.Form.NFD).filter { it in 'a'..'z' }

/** Includes the provinces merged in 2025, which geocoders still return. */
private val PROVINCES_BY_KEY: Map<String, String> = (
    "An Giang|Bà Rịa - Vũng Tàu|Bạc Liêu|Bắc Giang|Bắc Kạn|Bắc Ninh|Bến Tre|Bình Dương|Bình Định|Bình Phước|" +
        "Bình Thuận|Cà Mau|Cao Bằng|Cần Thơ|Đà Nẵng|Đắk Lắk|Đắk Nông|Điện Biên|Đồng Nai|Đồng Tháp|Gia Lai|Hà Giang|" +
        "Hà Nam|Hà Nội|Hà Tĩnh|Hải Dương|Hải Phòng|Hậu Giang|Hòa Bình|Huế|Hưng Yên|Khánh Hòa|Kiên Giang|Kon Tum|" +
        "Lai Châu|Lạng Sơn|Lào Cai|Lâm Đồng|Long An|Nam Định|Nghệ An|Ninh Bình|Ninh Thuận|Phú Thọ|Phú Yên|" +
        "Quảng Bình|Quảng Nam|Quảng Ngãi|Quảng Ninh|Quảng Trị|Sóc Trăng|Sơn La|Tây Ninh|Thái Bình|Thái Nguyên|" +
        "Thanh Hóa|Thừa Thiên Huế|Tiền Giang|Trà Vinh|Tuyên Quang|Vĩnh Long|Vĩnh Phúc|Yên Bái"
    ).split("|").associateBy(::foldedKey) + ("hochiminh" to "TP. Hồ Chí Minh")
