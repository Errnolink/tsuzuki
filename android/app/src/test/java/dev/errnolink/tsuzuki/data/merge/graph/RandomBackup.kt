package dev.errnolink.tsuzuki.data.merge.graph

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.random.Random

/** A made-up backup with few addresses, so that everything collides often. */
internal fun randomBackup(random: Random): JsonObject {
    fun chance(percent: Int) = random.nextInt(100) < percent
    fun source() = listOf(-7L, 1L, 2L).random(random)
    fun url() = "/" + "abcd".random(random)
    fun number() = random.nextLong(0, 4)
    return buildJsonObject {
        putJsonArray("backupManga") {
            repeat(random.nextInt(1, 9)) {
                val parent = chance(35)
                val address = url()
                addJsonObject {
                    put("source", if (parent) 6969L else source())
                    put("url", address)
                    put("title", if (chance(20)) "" else "T${number()}")
                    put("favorite", chance(if (parent) 70 else 25))
                    put("dateAdded", number())
                    put("version", number())
                    put("viewer_flags", number())
                    if (chance(30)) put("customTitle", "C${number()}")
                    if (chance(20)) put("notes", "N${number()}")
                    if (chance(15)) put("memo", listOf("{ \"x\": 1 }", "[1]", "no json", "base64:/w==", "{\"tsuzukiMerge\":{\"v\":1,\"title\":3}}").random(random))
                    if (chance(30)) putJsonArray("categories") { add(number()) }
                    if (chance(if (parent) 15 else 80)) {
                        putJsonArray("chapters") {
                            repeat(random.nextInt(1, 4)) {
                                addJsonObject {
                                    put("url", "/ch${number()}")
                                    put("read", chance(40))
                                    put("bookmark", chance(20))
                                    put("lastPageRead", number())
                                    put("version", number())
                                }
                            }
                        }
                        putJsonArray("history") {
                            repeat(random.nextInt(0, 3)) {
                                addJsonObject {
                                    put("url", "/ch${number()}")
                                    put("lastRead", number())
                                    put("readDuration", number())
                                }
                            }
                        }
                    }
                    if (chance(30)) {
                        putJsonArray("tracking") {
                            repeat(random.nextInt(1, 3)) {
                                addJsonObject {
                                    put("syncId", random.nextInt(1, 3))
                                    put("mediaId", number())
                                    put("mediaIdInt", if (chance(20)) number() else 0)
                                    put("trackingUrl", if (chance(50)) "u${number()}" else "")
                                    put("lastChapterRead", number())
                                    put("score", number())
                                    put("status", random.nextInt(0, 2))
                                }
                            }
                        }
                    }
                    if (parent && chance(90)) {
                        putJsonArray("mergedMangaReferences") {
                            repeat(random.nextInt(0, 4)) { index ->
                                addJsonObject {
                                    val self = index == 0 && chance(80) || chance(4)
                                    put("mangaSourceId", if (self) 6969L else source())
                                    put("mangaUrl", if (self && chance(90)) address else url())
                                    put("mergeUrl", if (chance(80)) address else url())
                                    put("chapterPriority", number() - 1)
                                    put("isInfoManga", chance(30))
                                    put("chapterSortMode", number())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
