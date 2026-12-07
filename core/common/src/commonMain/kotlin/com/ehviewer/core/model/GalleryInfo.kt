/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.ehviewer.core.model

interface GalleryInfo {
    /**
     * 字符串主键（picacg 的 24 位十六进制 id），其它源为 null。
     *
     * 带默认实现：只有 `GALLERIES.GID_TEXT` 那一列需要它，老实现（E 站、hitomi…）不用动。
     * 下载任务、跳详情、发请求都读它；[gid] 只是 60 bit 的键。
     */
    val gidText: String? get() = null

    /**
     * 站点标识，见 [SiteKey]。
     *
     * 三个站的 gallery id 都是纯数字，会撞号；数据库主键是 (SITE, GID)，
     * 所以凡是「拿 gid 去查库」的地方都必须同时带上它。
     */
    var site: String
    var gid: Long
    var token: String
    var title: String?
    var titleJpn: String?
    var thumbKey: String?
    var category: Int
    var posted: String?
    var uploader: String?
    var disowned: Boolean
    var rating: Float
    var rated: Boolean
    var simpleTags: List<String>?
    var pages: Int
    var thumbWidth: Int
    var thumbHeight: Int
    var simpleLanguage: String?

    /**
     * 网络收藏夹槽位：`-2` 没有网络收藏，`0..9` 是 E 站的收藏夹。
     *
     * **不要再拿它表示「本地收藏」**。24 版以前 `-1` 兼表本地收藏，导致「本地也收了、
     * 网络夹 3 也收了」这种状态存不下。25 版起本地收藏看 [localFavorited]（库里的镜像列）
     * 或 LOCAL_FAVORITES 表。
     */
    var favoriteSlot: Int

    /** 是否在本地收藏（与网络收藏夹互不影响）。 */
    var localFavorited: Boolean
    var favoriteName: String?
    var favoriteNote: String?

    fun generateSLang() {
        simpleLanguage = simpleTags?.let { generateSLangFromTags(it) }
            ?: title?.let { generateSLangFromTitle(it) }
    }

    companion object {
        val S_LANGS = arrayOf(
            "EN",
            "ZH",
            "ES",
            "KO",
            "RU",
            "FR",
            "PT",
            "TH",
            "DE",
            "IT",
            "VI",
            "PL",
            "HU",
            "NL",
        )
        private val S_LANG_PATTERNS = arrayOf(
            Regex(
                "[(\\[]eng(?:lish)?[)\\]]|英訳",
                RegexOption.IGNORE_CASE,
            ),
            // [(（\[]ch(?:inese)?[)）\]]|[汉漢]化|中[国國][语語]|中文|中国翻訳
            Regex(
                "[(\uFF08\\[]ch(?:inese)?[)\uFF09\\]]|[汉漢]化|中[国國][语語]|中文|中国翻訳",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "[(\\[]spanish[)\\]]|[(\\[]Español[)\\]]|スペイン翻訳",
                RegexOption.IGNORE_CASE,
            ),
            Regex("[(\\[]korean?[)\\]]|韓国翻訳", RegexOption.IGNORE_CASE),
            Regex("[(\\[]rus(?:sian)?[)\\]]|ロシア翻訳", RegexOption.IGNORE_CASE),
            Regex("[(\\[]fr(?:ench)?[)\\]]|フランス翻訳", RegexOption.IGNORE_CASE),
            Regex("[(\\[]portuguese|ポルトガル翻訳", RegexOption.IGNORE_CASE),
            Regex(
                "[(\\[]thai(?: ภาษาไทย)?[)\\]]|แปลไทย|タイ翻訳",
                RegexOption.IGNORE_CASE,
            ),
            Regex("[(\\[]german[)\\]]|ドイツ翻訳", RegexOption.IGNORE_CASE),
            Regex("[(\\[]italiano?[)\\]]|イタリア翻訳", RegexOption.IGNORE_CASE),
            Regex(
                "[(\\[]vietnamese(?: Tiếng Việt)?[)\\]]|ベトナム翻訳",
                RegexOption.IGNORE_CASE,
            ),
            Regex("[(\\[]polish[)\\]]|ポーランド翻訳", RegexOption.IGNORE_CASE),
            Regex("[(\\[]hun(?:garian)?[)\\]]|ハンガリー翻訳", RegexOption.IGNORE_CASE),
            Regex("[(\\[]dutch[)\\]]|オランダ翻訳", RegexOption.IGNORE_CASE),
        )
        val S_LANG_TAGS = arrayOf(
            "language:english",
            "language:chinese",
            "language:spanish",
            "language:korean",
            "language:russian",
            "language:french",
            "language:portuguese",
            "language:thai",
            "language:german",
            "language:italian",
            "language:vietnamese",
            "language:polish",
            "language:hungarian",
            "language:dutch",
        )

        private fun generateSLangFromTags(simpleTags: List<String>): String? {
            for (tag in simpleTags) {
                for (i in S_LANGS.indices) {
                    if (S_LANG_TAGS[i] == tag) {
                        return S_LANGS[i]
                    }
                }
            }
            return null
        }

        private fun generateSLangFromTitle(title: String): String? {
            for (i in S_LANGS.indices) {
                if (S_LANG_PATTERNS[i].containsMatchIn(title)) {
                    return S_LANGS[i]
                }
            }
            return null
        }

        const val NOT_FAVORITED = -2

        /**
         * 24 版以前的「只在本地收藏」哨兵值。
         *
         * 25 版起 [favoriteSlot] 里不会再出现它，只留常量给迁移与老数据识别用，业务代码别再用。
         */
        @Deprecated("用 localFavorited 判断本地收藏；这个值只给迁移和老数据用")
        const val LOCAL_FAVORITED = -1
    }
}
