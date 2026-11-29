package com.xiaoxin.paperreader.model

import android.graphics.Color

enum class BookFormat {
    EPUB, PDF, TXT, CBZ
}

data class BookItem(
    val id: String,
    val title: String,
    val author: String,
    val format: BookFormat,
    val localFilePath: String,
    val coverColorHex: String = "#D8D0C0",
    val coverImagePath: String? = null,
    val currentChapter: Int = 0,
    val currentPage: Int = 0,
    val totalPages: Int = 1,
    val progressPercent: Int = 0,
    val isFavorite: Boolean = false,
    val wordCountEstimate: Int = 6000,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L,
    val sourceUrl: String = "",
    val storeTitle: String = "",
    val fileSignature: String = ""
)

data class TocEntry(
    val title: String,
    val chapterIndex: Int,
    val anchor: String = ""
)

data class BookmarkItem(
    val id: String,
    val bookId: String,
    val label: String,
    val chapterIndex: Int,
    val pageIndex: Int,
    val snippet: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class HighlightNoteItem(
    val id: String,
    val bookId: String,
    val chapterIndex: Int,
    val pageIndex: Int,
    val selectedText: String,
    val noteText: String = "",
    val colorHex: String = "#E6D98C",
    val createdAt: Long = System.currentTimeMillis()
)

data class ReadingStats(
    val todayMinutes: Int = 0,
    val dailyGoalMinutes: Int = 30,
    val streakDays: Int = 1,
    val totalPagesTurned: Int = 0,
    val totalMinutesRead: Int = 0
)

enum class PaperTheme(
    val displayName: String,
    val paperHex: String,
    val surfaceHex: String,
    val inkHex: String,
    val mutedHex: String,
    val borderHex: String,
    val isDark: Boolean
) {
    CARTA_1200(
        displayName = "Kindle Carta 1200",
        paperHex = "#F3F2EC",
        surfaceHex = "#E8E6DD",
        inkHex = "#1A1A18",
        mutedHex = "#636159",
        borderHex = "#CECBC0",
        isDark = false
    ),
    SEPIA_COMFORT(
        displayName = "Kobo Sepia Giấy Cũ",
        paperHex = "#EFE4CE",
        surfaceHex = "#E4D6BA",
        inkHex = "#2A2119",
        mutedHex = "#6E5E4D",
        borderHex = "#D4C2A4",
        isDark = false
    ),
    BOOX_NEWSPRINT(
        displayName = "Boox Giấy Báo Xám",
        paperHex = "#E2E3DE",
        surfaceHex = "#D6D8D1",
        inkHex = "#141513",
        mutedHex = "#575953",
        borderHex = "#BFC2B9",
        isDark = false
    ),
    GIAY_DO(
        displayName = "Giấy Dó Cổ Điển",
        paperHex = "#F7EFE1",
        surfaceHex = "#ECE1CE",
        inkHex = "#241D17",
        mutedHex = "#736455",
        borderHex = "#DDD0B8",
        isDark = false
    ),
    SAGE_GREEN(
        displayName = "Giấy Xanh Dịu Mắt",
        paperHex = "#E3ECE4",
        surfaceHex = "#D5E2D7",
        inkHex = "#19241B",
        mutedHex = "#546958",
        borderHex = "#BFD1C2",
        isDark = false
    ),
    EINK_DARK(
        displayName = "E-Ink Đêm Mực Trắng",
        paperHex = "#1B1B19",
        surfaceHex = "#252522",
        inkHex = "#D6D3C9",
        mutedHex = "#8C897F",
        borderHex = "#383833",
        isDark = true
    );

    val paperColor: Int get() = Color.parseColor(paperHex)
    val surfaceColor: Int get() = Color.parseColor(surfaceHex)
    val inkColor: Int get() = Color.parseColor(inkHex)
    val mutedColor: Int get() = Color.parseColor(mutedHex)
    val borderColor: Int get() = Color.parseColor(borderHex)

    companion object {
        fun fromName(name: String?): PaperTheme =
            entries.firstOrNull { it.name == name } ?: CARTA_1200
    }
}

enum class SpreadMode(val displayName: String) {
    AUTO_12_7("Tự động 12.7\" (Ngang 2 trang)"),
    TWO_PAGE("Luôn mở 2 trang sách"),
    ONE_PAGE("Luôn đọc 1 trang");

    companion object {
        fun fromName(name: String?): SpreadMode =
            entries.firstOrNull { it.name == name } ?: AUTO_12_7
    }
}

enum class EinkRefreshMode(val pagesPerFlash: Int, val displayName: String) {
    EVERY_PAGE(1, "Nháy mỗi trang (Chuẩn E-Ink)"),
    EVERY_5_PAGES(5, "Nháy mỗi 5 trang (Dịu mắt)"),
    EVERY_10_PAGES(10, "Nháy mỗi 10 trang"),
    OFF(0, "Tắt nháy mực");

    companion object {
        fun fromName(name: String?): EinkRefreshMode =
            entries.firstOrNull { it.name == name } ?: EVERY_5_PAGES
    }
}

enum class ReaderFont(
    val shortLabel: String,
    val displayName: String,
    val cssFamily: String,
    val assetFileName: String?
) {
    LITERATA(
        shortLabel = "Literata",
        displayName = "Literata (Chuẩn Sách Điện Tử)",
        cssFamily = "'PR_Literata', Georgia, serif",
        assetFileName = "Literata.ttf"
    ),
    LORA(
        shortLabel = "Lora",
        displayName = "Lora (Văn Học Nhã Nam)",
        cssFamily = "'PR_Lora', Georgia, serif",
        assetFileName = "Lora.ttf"
    ),
    NEWSREADER(
        shortLabel = "Newsreader",
        displayName = "Newsreader (Tiểu Thuyết Báo Chí)",
        cssFamily = "'PR_Newsreader', Georgia, serif",
        assetFileName = "Newsreader.ttf"
    ),
    MERRIWEATHER(
        shortLabel = "Merriweather",
        displayName = "Merriweather (Mực Đậm E-Ink)",
        cssFamily = "'PR_Merriweather', Georgia, serif",
        assetFileName = "Merriweather.ttf"
    ),
    SPECTRAL(
        shortLabel = "Spectral",
        displayName = "Spectral (Sách Cổ Điển Pháp)",
        cssFamily = "'PR_Spectral', Georgia, serif",
        assetFileName = "Spectral.ttf"
    ),
    BE_VIETNAM(
        shortLabel = "Be Vietnam",
        displayName = "Be Vietnam Pro (Không Chân Việt)",
        cssFamily = "'PR_BeVietnam', sans-serif",
        assetFileName = "BeVietnamPro.ttf"
    ),
    CUSTOM_TTF(
        shortLabel = "Font Riêng",
        displayName = "Font .TTF/.OTF Cá Nhân",
        cssFamily = "'PR_CustomFont', 'PR_Literata', serif",
        assetFileName = null
    );

    companion object {
        fun fromName(name: String?): ReaderFont =
            entries.firstOrNull { it.name == name } ?: LITERATA
    }
}

enum class PdfCropMode(val displayName: String) {
    NONE("Nguyên bản (Không cắt)"),
    MEDIUM("Cắt lề vừa (7%)"),
    AUTO_TIGHT("Tự cắt sát lề trắng (KOReader)");

    companion object {
        fun fromName(name: String?): PdfCropMode =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

enum class FooterInfoMode(val displayName: String) {
    PAGE_AND_CHAPTER("Số trang & Chương"),
    TIME_LEFT_KINDLE("Thời gian đọc còn lại (Kindle)"),
    MINIMAL("Tối giản");

    companion object {
        fun fromName(name: String?): FooterInfoMode =
            entries.firstOrNull { it.name == name } ?: PAGE_AND_CHAPTER
    }
}

enum class VoiceTonePreset(val displayName: String, val shortLabel: String) {
    NATURAL("🎙 Tự nhiên gốc (Chuẩn phòng thu)", "🎛 Tự nhiên"),
    WARM_RADIO("📻 Radio Đêm Khuya (Ấm trầm, êm tai)", "📻 Radio Ấm"),
    CLEAR_STUDIO("✨ Rõ Nét Lời Thoại (Tăng chi tiết giọng)", "✨ Rõ nét");

    companion object {
        fun fromName(name: String?): VoiceTonePreset =
            entries.firstOrNull { it.name == name } ?: NATURAL
    }
}

data class ReaderSettings(
    val themeName: String = PaperTheme.CARTA_1200.name,
    val fontName: String = ReaderFont.LITERATA.name,
    val customFontLabel: String = "",
    val fontSizeSp: Int = 20,
    val fontWeight: Int = 400, // 400=Thường, 500=Đậm vừa, 600=Đậm rõ
    val lineHeight: Float = 1.72f,
    val marginLevel: Int = 2,
    val grainIntensity: Int = 45,
    val warmLightIntensity: Int = 14,
    val screenBrightness: Int = -1,
    val spreadModeName: String = SpreadMode.AUTO_12_7.name,
    val einkRefreshName: String = EinkRefreshMode.EVERY_5_PAGES.name,
    val volumeKeyTurn: Boolean = true,
    val justifyText: Boolean = true,
    val bionicReading: Boolean = false,
    val readingRuler: Boolean = false,
    val rulerYRatio: Float = 0.42f,
    val edgeGestureEnabled: Boolean = true,
    val autoTurnSeconds: Int = 0,
    val pdfCropModeName: String = PdfCropMode.NONE.name,
    val pdfContrastBoost: Float = 1.12f,
    val mangaRtl: Boolean = false,
    val footerModeName: String = FooterInfoMode.PAGE_AND_CHAPTER.name,
    val ttsSpeed: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val ttsVoiceMode: String = "CLOUD_VI", // "CLOUD_VI", "SHERPA_*", or Android Voice.name
    val ttsVoiceToneName: String = VoiceTonePreset.NATURAL.name,
    val ambientSoundName: String = "OFF",
    val ambientVolume: Int = 28
) {
    val theme: PaperTheme get() = PaperTheme.fromName(themeName)
    val font: ReaderFont get() = ReaderFont.fromName(fontName)
    val spreadMode: SpreadMode get() = SpreadMode.fromName(spreadModeName)
    val einkRefresh: EinkRefreshMode get() = EinkRefreshMode.fromName(einkRefreshName)
    val pdfCropMode: PdfCropMode get() = PdfCropMode.fromName(pdfCropModeName)
    val footerMode: FooterInfoMode get() = FooterInfoMode.fromName(footerModeName)
    val voiceTone: VoiceTonePreset get() = VoiceTonePreset.fromName(ttsVoiceToneName)
}
