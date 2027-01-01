package com.v2ray.ang.ui.premium.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreVpnConnectionQualityTest {
    @Test
    fun phoneQualityLabelsDoNotExposeSpeedThresholdOrMislabelUnknown() {
        assertEquals("Проверяем качество сети…", phoneConnectionQualityLabel(null))
        assertEquals("Скорость сети в норме", phoneConnectionQualityLabel(PreVpnConnectionQuality.Good))
        assertEquals("Плохое соединение", phoneConnectionQualityLabel(PreVpnConnectionQuality.Critical))
        assertEquals("Плохое соединение", phoneConnectionQualityLabel(PreVpnConnectionQuality.Unstable))
        assertEquals("Не удалось оценить качество сети", phoneConnectionQualityLabel(PreVpnConnectionQuality.Unknown))
        assertEquals("Не удалось оценить качество сети", phoneConnectionQualityLabel(PreVpnConnectionQuality.Offline))
    }


    @Test
    fun `warning is shown only for critical or offline states`() {
        assertFalse(PreVpnConnectionQuality.Good.shouldWarn)
        assertFalse(PreVpnConnectionQuality.Unknown.shouldWarn)
        assertFalse(PreVpnConnectionQuality.Unstable.shouldWarn)
        assertTrue(PreVpnConnectionQuality.Critical.shouldWarn)
        assertTrue(PreVpnConnectionQuality.Offline.shouldWarn)
    }

    @Test
    fun `underlying network status is visible for all probe outcomes`() {
        assertEquals("Проверяем качество исходной сети…", connectionQualityLabel(null))
        assertEquals("Исходная сеть: скорость от 8 Мбит/с", connectionQualityLabel(PreVpnConnectionQuality.Good))
        assertEquals("Исходная сеть: нестабильная связь", connectionQualityLabel(PreVpnConnectionQuality.Unstable))
        assertEquals("Исходная сеть: скорость ниже 8 Мбит/с", connectionQualityLabel(PreVpnConnectionQuality.Critical))
        assertEquals("Не удалось проверить исходную сеть", connectionQualityLabel(PreVpnConnectionQuality.Offline))
        assertEquals("Скорость исходной сети не определена", connectionQualityLabel(PreVpnConnectionQuality.Unknown))
    }

    @Test
    fun `offline when there is no active internet network`() {
        assertEquals(
            PreVpnConnectionQuality.Offline,
            classifyPreVpnConnection(
                snapshot(
                    hasActiveNetwork = false,
                    hasInternetCapability = false,
                    isValidated = false,
                ),
            ),
        )
    }

    @Test
    fun `offline when Android validation and real download both fail`() {
        assertEquals(
            PreVpnConnectionQuality.Offline,
            classifyPreVpnConnection(
                snapshot(
                    isValidated = false,
                    downstreamBandwidthKbps = null,
                ),
            ),
        )
    }

    @Test
    fun `measured working connection overrides temporary Android validation failure`() {
        assertEquals(
            PreVpnConnectionQuality.Good,
            classifyPreVpnConnection(
                snapshot(
                    isValidated = false,
                    downstreamBandwidthKbps = 12_000,
                ),
            ),
        )
    }

    @Test
    fun `failed speed endpoint on validated network does not create a false warning`() {
        assertEquals(
            PreVpnConnectionQuality.Unknown,
            classifyPreVpnConnection(snapshot(downstreamBandwidthKbps = null)),
        )
    }

    @Test
    fun `bandwidth below one megabyte per second marks the connection critical`() {
        assertEquals(
            PreVpnConnectionQuality.Critical,
            classifyPreVpnConnection(
                snapshot(
                    downstreamBandwidthKbps = 7_999,
                ),
            ),
        )
    }

    @Test
    fun `exactly one megabyte per second does not warn`() {
        val quality = classifyPreVpnConnection(
            snapshot(
                downstreamBandwidthKbps = 8_000,
            ),
        )
        assertFalse(quality.shouldWarn)
    }

    @Test
    fun `bandwidth above one megabyte per second does not warn`() {
        val quality = classifyPreVpnConnection(
            snapshot(
                downstreamBandwidthKbps = 8_001,
            ),
        )
        assertFalse(quality.shouldWarn)
    }

    @Test
    fun `downloaded bytes are converted to kilobits per second`() {
        assertEquals(500, calculateDownloadedBandwidthKbps(downloadedBytes = 125_000L, elapsedMs = 2_000L))
    }

    @Test
    fun `bandwidth below one megabyte per second warns independently of Android validation`() {
        assertEquals(
            PreVpnConnectionQuality.Critical,
            classifyPreVpnConnection(
                snapshot(
                    isValidated = false,
                    downstreamBandwidthKbps = 7_999,
                ),
            ),
        )
    }

    private fun snapshot(
        hasActiveNetwork: Boolean = true,
        hasInternetCapability: Boolean = true,
        isValidated: Boolean = true,
        downstreamBandwidthKbps: Int? = 10_000,
    ) = PreVpnConnectionSnapshot(
        hasActiveNetwork = hasActiveNetwork,
        hasInternetCapability = hasInternetCapability,
        isValidated = isValidated,
        downstreamBandwidthKbps = downstreamBandwidthKbps,
    )

    @Test
    fun tvStatusUsesExactlyOneQualityMessage() {
        for (quality in listOf(PreVpnConnectionQuality.Critical, PreVpnConnectionQuality.Unstable, PreVpnConnectionQuality.Offline)) {
            assertEquals("Плохое соединение", tvConnectedSubtitle(quality))
            assertEquals("Подключено", tvConnectedTitle(quality))
        }
        for (quality in listOf(null, PreVpnConnectionQuality.Good, PreVpnConnectionQuality.Unknown)) {
            assertEquals("Ваше соединение безопасно", tvConnectedSubtitle(quality))
            assertEquals("Всё в порядке", tvConnectedTitle(quality))
        }
    }

    @Test
    fun tvQualityNeedsTwoPoorSamplesAndTwoGoodSamples() {
        val stable = TvConnectionQualityStabilizer()
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Good))
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Critical))
        assertTrue(stable.needsConfirmation)
        assertEquals(PreVpnConnectionQuality.Unstable, stable.record(PreVpnConnectionQuality.Unstable))
        assertFalse(stable.needsConfirmation)
        assertEquals(PreVpnConnectionQuality.Unstable, stable.record(PreVpnConnectionQuality.Good))
        assertTrue(stable.needsConfirmation)
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Good))
        assertFalse(stable.needsConfirmation)
    }

    @Test
    fun tvQualityIgnoresSingleDipAndUnknownMeasurement() {
        val stable = TvConnectionQualityStabilizer(PreVpnConnectionQuality.Good)
        stable.record(PreVpnConnectionQuality.Critical)
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Good))
        assertFalse(stable.needsConfirmation)
        stable.record(PreVpnConnectionQuality.Critical)
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Unknown))
        assertFalse(stable.needsConfirmation)
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Critical))
        assertTrue(stable.needsConfirmation)
    }

    @Test
    fun tvQualityRetainsWarningUntilRecoveryIsConfirmed() {
        val stable = TvConnectionQualityStabilizer(PreVpnConnectionQuality.Critical)
        stable.record(PreVpnConnectionQuality.Good)
        assertEquals(PreVpnConnectionQuality.Critical, stable.record(PreVpnConnectionQuality.Unknown))
        assertEquals(PreVpnConnectionQuality.Critical, stable.record(PreVpnConnectionQuality.Good))
        assertEquals(PreVpnConnectionQuality.Good, stable.record(PreVpnConnectionQuality.Good))
    }

    @Test
    fun tvQualityFirstPoorSampleRequiresConfirmation() {
        val stable = TvConnectionQualityStabilizer()
        assertEquals(null, stable.record(PreVpnConnectionQuality.Critical))
        assertTrue(stable.needsConfirmation)
        assertEquals(PreVpnConnectionQuality.Critical, stable.record(PreVpnConnectionQuality.Critical))
    }
}
