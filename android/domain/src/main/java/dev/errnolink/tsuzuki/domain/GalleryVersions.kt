package dev.errnolink.tsuzuki.domain

import tachiyomi.domain.chapter.model.Chapter

/**
 * The chapters of an E-Hentai gallery are its versions, and each holds all pages of the one before. So the newest is the
 * one to read, and once it is read nothing is left. A source lists the newest first, whatever order the reader chose.
 */
fun List<Chapter>.newestVersion(): Chapter? = minByOrNull { it.sourceOrder }
