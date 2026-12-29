package com.vision.kiosk.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LocationsTest {
    private val list = Locations.parse(
        "İstanbul\tŞile\t41.17\t29.61\nSinop\tMerkez\t42.02\t35.15\nSinop\tGerze\t41.80\t35.20\nbozuk satır\n"
    )

    @Test fun `iller ve ilceler gruplanir`() {
        assertEquals(listOf("İstanbul", "Sinop"), list.map { it.name })
        assertEquals(listOf("Merkez", "Gerze"), list[1].districts.map { it.name })
    }

    @Test fun `arama turkce harf farkini gozetmez`() {
        assertEquals(listOf("Şile"), Locations.search(list, "sile").map { it.label })
        assertEquals(listOf("Sinop", "Gerze"), Locations.search(list, "SİNOP").map { it.label })
    }
}
