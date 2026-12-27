package dev.errnolink.tsuzuki.designsystem

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import java.lang.Character.UnicodeScript

/**
 * Scripts whose letters join. Android draws them without letter spacing.
 * By name: Android before 14 has no constant for the last two, and asking for it crashed the app at start.
 */
private val JoinedScripts = setOf("ARABIC", "SYRIAC", "MONGOLIAN", "NKO", "MANDAIC", "PHAGS_PA", "HANIFI_ROHINGYA", "SOGDIAN")

/** Arabic starts at U+0600 and nothing before it joins, so most words are done at a glance. */
private fun CharSequence.hasJoinedLetters(): Boolean = any { it >= '\u0600' } && codePoints().anyMatch { UnicodeScript.of(it).name in JoinedScripts }

/**
 * This style as [words] can wear it. Android leaves the letter spacing out where letters join, but counts it when it
 * measures: a tight heading in Arabic came out narrower than it is drawn, and ended in dots with the whole line free.
 */
fun TextStyle.forWords(words: CharSequence): TextStyle = if (letterSpacing.value != 0f && words.hasJoinedLetters()) copy(letterSpacing = 0.sp) else this
