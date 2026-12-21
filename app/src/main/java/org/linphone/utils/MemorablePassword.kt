package org.linphone.utils

import kotlin.random.Random

/**
 * Simple human-friendly password generator for Admin onboarding:
 * two short common words + two digits (e.g. "river-mango42").
 * Easy to remember and to type manually; not a high-security secret.
 */
object MemorablePassword {
    private val words = listOf(
        "river", "mango", "tiger", "apple", "lotus", "cloud", "forest", "cherry",
        "melody", "copper", "silver", "garden", "planet", "camera", "travel", "window",
        "sunny", "happy", "clever", "bright", "spring", "summer", "autumn", "winter",
        "orange", "banana", "coffee", "candy", "diamond", "feather", "harbor", "island",
        "jungle", "kitchen", "lantern", "mirror", "notebook", "ocean", "piano", "queen",
        "rocket", "sailor", "temple", "umbrella", "valley", "whisper", "yellow", "zebra"
    )

    fun generate(): String {
        val first = words.random(Random)
        val second = words.filter { it != first }.random(Random)
        return "$first-$second${Random.nextInt(10, 100)}"
    }
}
