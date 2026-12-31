/*
 * What is known per model. This is the one place to change when a real pair answers
 * something new. Everything here is only a first guess: Buds.kt asks the buds what they
 * support and goes by the answers.
 */
package app.offbeat.bmap

data class Model(
    val productId: Int,
    val name: String,
    /** RFCOMM channels to try, in order. */
    val channels: List<Int> = listOf(2, 8, 1),
    /** Built in modes, used only if the buds do not name them. */
    val quietSlot: Int = 0,
    val awareSlot: Int = 1,
    /**
     * Highest mode slot to ask about. Asking past the end only returns an error,
     * so this is a stop, not a claim.
     */
    val lastSlot: Int = 10,
    /** Newest firmware seen on real buds to take the Off write and keep cancelling noise anyway. */
    val offIgnoredUpTo: String? = null,
    /** A note for the check screen on where the facts come from. */
    val source: String,
) {
    /** True up to that firmware, and while the buds have not said which one they have. */
    fun ignoresOff(firmware: String): Boolean {
        val known = offIgnoredUpTo?.let(::numbers) ?: return false
        val now = numbers(firmware)
        for (i in known.indices) {
            val n = now.getOrNull(i) ?: return true
            if (n != known[i]) return n < known[i]
        }
        return true
    }

    private fun numbers(v: String) = v.substringBefore('+').split('.').mapNotNull(String::toIntOrNull)
}

object Models {
    /**
     * QC Ultra Earbuds, 1st gen, codename "scotty". Read on real buds with firmware 4.9.32 by the
     * Perch project: [31.10] is not supported, [31.6] answers with 48 bytes, slots 0-2 are Quiet,
     * Aware and Immersion, and 3 and up are free. The 48-byte form carries an ANC byte, but real
     * buds on 4.9.32 ignored a mode with that byte at 0, so these get a halfway mode instead.
     */
    val SCOTTY = Model(0x4072, "QC Ultra Earbuds", offIgnoredUpTo = "4.9.32", source = "1st gen, 4.9.32 ignores ANC off")

    /** QC Ultra Earbuds, 2nd gen, "edith": live settings in [31.10], checked on hardware by bosectl. */
    val EDITH = Model(0x4062, "QC Ultra Earbuds (2nd Gen)", source = "2nd gen, layout checked by bosectl")

    private val all = listOf(
        SCOTTY,
        EDITH,
        Model(0x4064, "QC Earbuds II", listOf(8, 2, 1), lastSlot = 3, source = "44-byte modes, no ANC switch seen"),
        Model(0x402F, "QuietComfort Earbuds", listOf(8, 2, 1), lastSlot = 3, source = "checked by bosectl, no ANC switch"),
        Model(0x4068, "Ultra Open Earbuds", source = "open ear, no noise cancelling"),
        Model(0x4066, "QC Ultra Headphones", source = "1st gen headphones, 47-byte modes, no ANC switch"),
        Model(0x4082, "QC Ultra Headphones (2nd Gen)", source = "live settings checked by bosectl"),
        Model(0x4083, "QuietComfort Headphones (2nd Gen)", source = "same layout as 0x4082"),
        Model(0x4075, "QuietComfort Headphones", listOf(8, 2, 1), lastSlot = 3, source = "47-byte modes, no ANC switch"),
        Model(0x4039, "QuietComfort 45", listOf(8, 2, 1), lastSlot = 3, source = "47-byte modes, no ANC switch"),
        Model(0x4024, "NC Headphones 700", listOf(8, 2, 1), lastSlot = -1, source = "ANC switch in [1.5]"),
    ).associateBy { it.productId }

    fun of(productId: Int): Model =
        all[productId] ?: Model(productId, "Bose 0x%04X".format(productId), source = "not in the list")

    /** Best guess from the Bluetooth name, only to pick which channel to try first. */
    fun channelsFor(name: String?): List<Int> {
        val n = name.orEmpty().lowercase()
        val old = listOf("earbuds ii", "quietcomfort earbuds", "qc45", "quietcomfort 45", "700")
        return if (old.any { it in n } && "ultra" !in n) listOf(8, 2, 1) else listOf(2, 8, 1)
    }
}
