package com.v2ray.ang.ui.premium.vpn

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class VpnConnectionState {
    Disconnected,
    Connecting,
    Connected,
}

enum class VpnRegionAvailability {
    /** A fresh response from the server says this region can accept assignments. */
    AVAILABLE,
    /** A fresh response from the server says no node can accept assignments. */
    UNAVAILABLE,
    /** Cached name, failed refresh, or no authoritative status yet. */
    CHECKING,
}

data class VpnLocationOption(
    val id: String,
    val title: String,
    val importText: String = "",
    val availability: VpnRegionAvailability = VpnRegionAvailability.CHECKING,
) {
    private fun sourceLocationLabel(): String {
        if (importText.isNotBlank() && '#' in importText) {
            val rawFragment = importText.substringAfter('#', "").trim()
            val decodedFragment = try {
                URLDecoder.decode(rawFragment, StandardCharsets.UTF_8.name()).trim()
            } catch (_: Exception) {
                rawFragment
            }
            if (
                decodedFragment.startsWith("In ", ignoreCase = true) ||
                isRussianLocationLabel(decodedFragment) ||
                countryCodeFromFlag(decodedFragment).isNotBlank()
            ) {
                return decodedFragment
            }
        }
        return title.trim()
    }

    fun cityLabel(): String {
        val value = sourceLocationLabel()
        if (countryCodeFromFlag(value).isNotBlank()) return stripLeadingFlag(value)
        if (value.startsWith("In ", ignoreCase = true)) return value
        if (isRussianLocationLabel(value)) return value

        val lower = value.lowercase().replace('_', '-').replace('.', '-').replace(' ', '-')
        return when {
            value.isBlank() -> "Париж"
            lower.contains("paris") || lower.contains("париж") || lower.contains("france") || hasLocationToken(lower, "fr") -> "Париж"
            lower.contains("frankfurt") || lower.contains("germany") || hasLocationToken(lower, "de") -> "Франкфурт"
            lower.contains("amsterdam") || lower.contains("netherlands") || hasLocationToken(lower, "nl") -> "Амстердам"
            lower.contains("moscow") || lower.contains("москва") || hasLocationToken(lower, "ru") -> "Москва"
            lower.contains("warsaw") || hasLocationToken(lower, "pl") -> "Варшава"
            lower.contains("london") || hasLocationToken(lower, "uk") || hasLocationToken(lower, "gb") -> "Лондон"
            lower.contains("new-york") || lower.contains("newyork") || hasLocationToken(lower, "us") || hasLocationToken(lower, "usa") -> "Нью-Йорк"
            lower.contains("stockholm") || hasLocationToken(lower, "se") -> "Стокгольм"
            lower.contains("helsinki") || hasLocationToken(lower, "fi") -> "Хельсинки"
            lower.contains("madrid") || hasLocationToken(lower, "es") -> "Мадрид"
            lower.contains("milan") || hasLocationToken(lower, "it") -> "Милан"
            lower.contains("istanbul") || hasLocationToken(lower, "tr") -> "Стамбул"
            lower.contains("singapore") || hasLocationToken(lower, "sg") -> "Сингапур"
            lower.contains("skryon") -> "Париж"
            lower.contains("europe") || hasLocationToken(lower, "eu") -> "Европа"
            else -> value
        }
    }

    fun countryCodeLabel(): String {
        val sourceValue = sourceLocationLabel()
        val flagCode = countryCodeFromFlag(sourceValue)
        if (flagCode.isNotBlank()) return flagCode

        val value = sourceValue
            .lowercase()
            .replace('_', '-')
            .replace('.', '-')
            .replace(' ', '-')
        return when {
            value.contains("германия") -> "DE"
            value.contains("франция") -> "FR"
            value.contains("нидерланды") -> "NL"
            value.contains("россия") -> "RU"
            value.contains("польша") -> "PL"
            value.contains("великобритания") -> "UK"
            value.contains("сша") -> "US"
            value.contains("швеция") -> "SE"
            value.contains("финляндия") -> "FI"
            value.contains("испания") -> "ES"
            value.contains("италия") -> "IT"
            value.contains("турция") -> "TR"
            value.contains("сингапур") -> "SG"
            value.contains("гонконг") -> "HK"
            value.contains("япония") -> "JP"
            value.contains("казахстан") -> "KZ"
            value.contains("украина") -> "UA"
            value.contains("австрия") -> "AT"
            value.contains("бельгия") -> "BE"
            value.contains("швейцария") -> "CH"
            value.contains("чехия") -> "CZ"
            value.contains("дания") -> "DK"
            value.contains("эстония") -> "EE"
            value.contains("ирландия") -> "IE"
            value.contains("литва") -> "LT"
            value.contains("латвия") -> "LV"
            value.contains("норвегия") -> "NO"
            value.contains("португалия") -> "PT"
            value.contains("румыния") -> "RO"
            value.contains("germany") || value.contains("deutschland") -> "DE"
            value.contains("france") -> "FR"
            value.contains("netherlands") || value.contains("nederland") -> "NL"
            value.contains("russia") -> "RU"
            value.contains("poland") -> "PL"
            value.contains("united-kingdom") -> "UK"
            value.contains("united-states") || value.contains("america") -> "US"
            value.contains("sweden") -> "SE"
            value.contains("finland") -> "FI"
            value.contains("spain") -> "ES"
            value.contains("italy") -> "IT"
            value.contains("turkey") -> "TR"
            value.contains("singapore") -> "SG"
            value.contains("hong-kong") -> "HK"
            value.contains("japan") -> "JP"
            value.contains("kazakhstan") -> "KZ"
            value.contains("ukraine") -> "UA"
            cityLabel() == "Париж" -> "FR"
            cityLabel() == "Франкфурт" -> "DE"
            cityLabel() == "Амстердам" -> "NL"
            cityLabel() == "Москва" -> "RU"
            cityLabel() == "Варшава" -> "PL"
            cityLabel() == "Лондон" -> "UK"
            cityLabel() == "Нью-Йорк" -> "US"
            cityLabel() == "Стокгольм" -> "SE"
            cityLabel() == "Хельсинки" -> "FI"
            cityLabel() == "Мадрид" -> "ES"
            cityLabel() == "Милан" -> "IT"
            cityLabel() == "Стамбул" -> "TR"
            cityLabel() == "Сингапур" -> "SG"
            cityLabel() == "Европа" -> "EU"
            hasLocationToken(value, "fr") -> "FR"
            hasLocationToken(value, "de") -> "DE"
            hasLocationToken(value, "nl") -> "NL"
            hasLocationToken(value, "ru") -> "RU"
            hasLocationToken(value, "pl") -> "PL"
            hasLocationToken(value, "uk") || hasLocationToken(value, "gb") -> "UK"
            hasLocationToken(value, "us") || hasLocationToken(value, "usa") -> "US"
            hasLocationToken(value, "se") -> "SE"
            hasLocationToken(value, "fi") -> "FI"
            hasLocationToken(value, "es") -> "ES"
            hasLocationToken(value, "it") -> "IT"
            hasLocationToken(value, "tr") -> "TR"
            hasLocationToken(value, "sg") -> "SG"
            hasLocationToken(value, "eu") -> "EU"
            else -> "VPN"
        }
    }

    fun regionLabel(): String {
        val city = cityLabel()
        if (city.startsWith("In ", ignoreCase = true) || isRussianLocationLabel(city)) return city
        return when (city) {
            "Париж" -> "Регион FR"
            "Франкфурт" -> "Регион DE"
            "Амстердам" -> "Регион NL"
            "Москва" -> "Регион RU"
            "Варшава" -> "Регион PL"
            "Лондон" -> "Регион UK"
            "Нью-Йорк" -> "Регион US"
            "Европа" -> "Регион EU"
            else -> city
        }
    }
}

private val RUSSIAN_LOCATION_PREFIXES = listOf(
    "Австрия",
    "Бельгия",
    "Болгария",
    "Канада",
    "Швейцария",
    "Чехия",
    "Германия",
    "Дания",
    "Эстония",
    "Испания",
    "Финляндия",
    "Франция",
    "Великобритания",
    "Греция",
    "Гонконг",
    "Хорватия",
    "Венгрия",
    "Ирландия",
    "Израиль",
    "Исландия",
    "Италия",
    "Япония",
    "Казахстан",
    "Литва",
    "Люксембург",
    "Латвия",
    "Молдова",
    "Нидерланды",
    "Норвегия",
    "Польша",
    "Португалия",
    "Румыния",
    "Сербия",
    "Россия",
    "Швеция",
    "Сингапур",
    "Словения",
    "Словакия",
    "Турция",
    "Украина",
    "США",
)

private fun countryCodeFromFlag(value: String): String {
    val text = value.trim()
    if (text.isEmpty()) return ""

    val first = Character.codePointAt(text, 0)
    val firstLength = Character.charCount(first)
    if (text.length <= firstLength) return ""

    val second = Character.codePointAt(text, firstLength)
    val base = 0x1F1E6
    if (first !in base..(base + 25) || second !in base..(base + 25)) return ""

    val firstLetter = ('A'.code + (first - base)).toChar()
    val secondLetter = ('A'.code + (second - base)).toChar()
    return "$firstLetter$secondLetter"
}

private fun stripLeadingFlag(value: String): String {
    val text = value.trim()
    if (countryCodeFromFlag(text).isBlank()) return text

    val first = Character.codePointAt(text, 0)
    val firstLength = Character.charCount(first)
    val second = Character.codePointAt(text, firstLength)
    val secondLength = Character.charCount(second)
    return text
        .substring(firstLength + secondLength)
        .trimStart()
        .trimStart('•', '·', '-', '—', '|')
        .trimStart()
}

private fun isRussianLocationLabel(value: String): Boolean {
    val normalized = value.trim()
    return RUSSIAN_LOCATION_PREFIXES.any { country ->
        normalized.equals(country, ignoreCase = true) ||
            normalized.startsWith("$country ", ignoreCase = true) ||
            normalized.endsWith(", $country", ignoreCase = true)
    }
}

private fun hasLocationToken(value: String, token: String): Boolean {
    return Regex("(^|[^a-z0-9])${Regex.escape(token.lowercase())}([^a-z0-9]|$)").containsMatchIn(value)
}

data class VpnMainUiState(
    val activationKey: String = "",
    val locations: List<VpnLocationOption> = VpnDemoData.loadingLocations,
    val selectedLocation: VpnLocationOption = VpnDemoData.loadingLocations.first(),
    val randomRegion: Boolean = true,
    val connectionState: VpnConnectionState = VpnConnectionState.Disconnected,
    val elapsedSeconds: Long = 0L,
    val locationsLoading: Boolean = false,
    val locationsError: String = "",
    val regionsLastUpdatedAtMillis: Long = 0L,
) {
    val formattedDuration: String
        get() {
            val hours = elapsedSeconds / 3600
            val minutes = (elapsedSeconds % 3600) / 60
            val seconds = elapsedSeconds % 60
            return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        }

    /**
     * Lightweight connection-stage hint shared by handheld and TV screens.
     * Connecting is not proof of a working tunnel; Connected is set only
     * after verified traffic. Error text is already shown via locationsError.
     */
    val connectionNotice: String
        get() = when {
            connectionState != VpnConnectionState.Connecting -> ""
            locationsError.isNotBlank() -> ""
            else -> "Подключаем VPN и проверяем соединение…"
        }

    val protectionLabel: String
        get() = when (connectionState) {
            VpnConnectionState.Connected -> "Protected"
            VpnConnectionState.Connecting -> "Securing tunnel"
            VpnConnectionState.Disconnected -> "Not protected"
        }

    val connectButtonLabel: String
        get() = when (connectionState) {
            VpnConnectionState.Disconnected -> "Connect"
            VpnConnectionState.Connecting -> "Connecting..."
            VpnConnectionState.Connected -> "Disconnect"
        }

    // Directory health is advisory. CHECKING may still request an authenticated
    // lease; only the backend can authorize a session. Prefer fresh live pools.
    val connectionCandidates: List<VpnLocationOption>
        get() {
            val known = locations.filter { (it.id.toLongOrNull() ?: 0L) > 0L }
            if (!randomRegion) {
                return known.filter {
                    it.id == selectedLocation.id &&
                        it.availability != VpnRegionAvailability.UNAVAILABLE
                }
            }
            val live = known.filter { it.availability == VpnRegionAvailability.AVAILABLE }
            return live.ifEmpty { known.filter { it.availability == VpnRegionAvailability.CHECKING } }
        }

    val connectButtonEnabled: Boolean
        get() = when (connectionState) {
            VpnConnectionState.Disconnected -> activationKey.isNotBlank() && connectionCandidates.isNotEmpty()
            VpnConnectionState.Connecting -> false
            VpnConnectionState.Connected -> true
        }

    val timerVisible: Boolean
        get() = connectionState == VpnConnectionState.Connected
}

object VpnDemoData {
    val loadingLocations: List<VpnLocationOption> = listOf(
        VpnLocationOption(id = "loading", title = "Загрузка серверов"),
    )

    val unavailableLocations: List<VpnLocationOption> = listOf(
        VpnLocationOption(id = "unavailable", title = "Серверы недоступны"),
    )

    val locations: List<VpnLocationOption> = listOf(
        VpnLocationOption(id = "1", title = "Singapore", availability = VpnRegionAvailability.AVAILABLE),
        VpnLocationOption(id = "2", title = "Amsterdam", availability = VpnRegionAvailability.AVAILABLE),
        VpnLocationOption(id = "3", title = "Frankfurt", availability = VpnRegionAvailability.AVAILABLE),
    )

    fun disconnectedState(): VpnMainUiState = VpnMainUiState(
        activationKey = "EVPN-24H9-X2Q7",
        locations = locations,
        selectedLocation = locations.first(),
        connectionState = VpnConnectionState.Disconnected,
        elapsedSeconds = 0L,
    )

    fun connectedState(): VpnMainUiState = VpnMainUiState(
        activationKey = "EVPN-24H9-X2Q7",
        locations = locations,
        selectedLocation = locations.first(),
        connectionState = VpnConnectionState.Connected,
        elapsedSeconds = 763L,
    )
}
