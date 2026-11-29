package com.xiaoxin.paperreader.storage

import android.content.Context
import com.xiaoxin.paperreader.model.BookFormat
import com.xiaoxin.paperreader.model.BookItem
import java.io.File

data class ClassicBookTemplate(
    val id: String,
    val fileName: String,
    val title: String,
    val author: String,
    val coverColorHex: String,
    val content: String
)

object StarterBooks {

    fun createIfNeeded(context: Context): List<BookItem> {
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val list = mutableListOf<BookItem>()

        val guideFile = File(booksDir, "starter_van_hoc_viet.txt")
        guideFile.writeText(VAN_HOC_SAMPLE.trimIndent(), Charsets.UTF_8)
        list.add(
            BookItem(
                id = "starter-van-hoc",
                title = "Tuyển Tập Truyện Ngắn & Sổ Tay Tinh Hoa v2.0",
                author = "Thạch Lam • Nguyễn Tuân • Cẩm Nang E-Ink",
                format = BookFormat.TXT,
                localFilePath = guideFile.absolutePath,
                coverColorHex = "#C8BFA8",
                wordCountEstimate = 1650,
                addedAt = System.currentTimeMillis() - 10_000L,
                lastReadAt = System.currentTimeMillis() - 5_000L
            )
        )

        val kieuFile = File(booksDir, "starter_truyen_kieu.txt")
        if (!kieuFile.exists()) {
            kieuFile.writeText(TRUYEN_KIEU_SAMPLE.trimIndent(), Charsets.UTF_8)
        }
        list.add(
            BookItem(
                id = "starter-truyen-kieu",
                title = "Truyện Kiều (Trích Đoạn Kinh Điển)",
                author = "Nguyễn Du",
                format = BookFormat.TXT,
                localFilePath = kieuFile.absolutePath,
                coverColorHex = "#B7C4B8",
                wordCountEstimate = 900,
                addedAt = System.currentTimeMillis() - 20_000L
            )
        )

        return list
    }

    fun getExtraClassics(): List<ClassicBookTemplate> = listOf(
        ClassicBookTemplate(
            id = "classic-lao-hac",
            fileName = "classic_lao_hac.txt",
            title = "Lão Hạc (Trích Tuyển Văn Học Hiện Thực)",
            author = "Nam Cao",
            coverColorHex = "#C9B8B2",
            content = LAO_HAC_SAMPLE.trimIndent()
        ),
        ClassicBookTemplate(
            id = "classic-tat-den",
            fileName = "classic_tat_den.txt",
            title = "Tắt Đèn (Trích Đoạn Đặc Sắc)",
            author = "Ngô Tất Tố",
            coverColorHex = "#B6BFC9",
            content = TAT_DEN_SAMPLE.trimIndent()
        ),
        ClassicBookTemplate(
            id = "classic-suy-tuong",
            fileName = "classic_suy_tuong.txt",
            title = "Suy Tưởng (Meditations — Triết Học Khắc Kỷ)",
            author = "Marcus Aurelius",
            coverColorHex = "#CDBF9E",
            content = MEDITATIONS_VI_SAMPLE.trimIndent()
        )
    )

    private const val VAN_HOC_SAMPLE = """
Chương 1: Sổ Tay Tinh Hoa Giấy Mực 12.7 (Bản Nâng Cấp v2.0)

Chào mừng bạn đến với Giấy Mực 12.7 v2.0 — phiên bản hội tụ tinh hoa của những trình đọc sách hàng đầu thế giới (KOReader, Moon+ Reader Pro, Boox NeoReader, Kindle Scribe, Kobo Elipsa và Readest) dành riêng cho màn hình lớn 12.7 inch của Lenovo Xiaoxin Pad Pro.

Những vũ khí đọc sách mới nhất bạn vừa được trang bị:
• Vuốt dọc sát mép trái màn hình để tăng/giảm Độ sáng; vuốt dọc sát mép phải màn hình để chỉnh Đèn vàng ấm ComfortLight tức thì (tinh hoa Moon+ Reader).
• Nhấn giữ chọn bất kỳ câu văn nào trên trang sách để Tô sáng (Highlight), viết Ghi chú giấy dán (Sticky Note kiểu Kindle Scribe), Tra cứu từ vựng hoặc Nghe đọc câu đó.
• Nút "Nghe sách" trên thanh công cụ trên cùng giúp đọc thành tiếng tiếng Việt toàn bộ chương sách (Text-To-Speech), tự chuyển sang chương kế tiếp khi đọc hết.
• Trong tab "Chữ & Công cụ": Bật Chữ dẫn mắt Bionic Reading (đọc lướt nhanh hơn 30%), tăng Độ đậm nét mực in (Kindle Bold), bật Thước đọc tập trung (kéo lên xuống trực tiếp trên màn hình), hoặc bật Tự động lật trang rảnh tay khi dựng máy trên bàn.
• Khi đọc PDF hoặc truyện tranh CBZ: Hỗ trợ Tự cắt sát lề trắng thừa (KOReader Auto-Crop), Tăng độ đậm mực scan mờ (Boox Contrast Boost), và chế độ Đọc Phải sang Trái chuẩn Manga Nhật.
• Chạm nhẹ vào dòng trạng thái cuối trang để đổi giữa Số trang, Thời gian đọc còn lại trong chương (kiểu Kindle) hoặc Tối giản.

Chương 2: Hai Đứa Trẻ — Thạch Lam

Tiếng trống thu không trên cái chòi của huyện nhỏ; từng tiếng một vang ra để gọi buổi chiều. Phương tây đỏ rực như lửa cháy và những đám mây ánh hồng như hòn than sắp tàn. Dãy tre làng trước mặt đen lại và cắt hình rõ rệt trên nền trời.

Chiều, chiều rồi. Một chiều êm ả như ru, văng vẳng tiếng ếch nhái kêu ran ngoài đồng ruộng theo gió nhẹ đưa vào. Trong cửa hàng hơi tối, muỗi đã bắt đầu vo ve. Liên ngồi yên lặng bên mấy quả thuốc sơn đen; đôi mắt chị bóng tối ngập đầy dần và cái buồn của buổi chiều quê thấm thía vào tâm hồn ngây thơ của chị; Liên không hiểu sao, nhưng chị thấy lòng buồn man mác trước cái giờ khắc của ngày tàn.

Liên nhìn ra phố. Các nhà đã lên đèn cả rồi, đèn treo trong nhà bác phở Mỹ, đèn hoa kỳ leo lét trong nhà ông Cửu, và đèn dây sáng xanh trong hiệu khách. Những nguồn ánh sáng đều chiếu ra ngoài phố khiến cát lấp lánh từng chỗ và đường mấp mô thêm vì những hòn đá nhỏ một bên sáng một bên tối.

Chợ họp giữa phố đã vãn từ lâu. Người về hết và tiếng ồn ào cũng mất. Trên đất chỉ còn rác rưởi, vỏ bưởi, vỏ thị, lá nhãn và lá mía. Một mùi âm ẩm bốc lên, hơi nóng của ban ngày lẫn mùi cát bụi quen thuộc quá, khiến chị em Liên tưởng là mùi riêng của đất, của quê hương này.

Chương 3: Chữ Người Tử Tù — Nguyễn Tuân

Huấn Cao lạnh lùng chúc mũi gông nặng, khom mình thúc mạnh đầu thang gông xuống thềm đá tảng đánh thuỳnh một cái. Then ngang chiếc gông bị giật mạnh, đập vào cổ năm người sau, làm họ nhăn mặt.

Đêm cuối cùng trong buồng giam chật hẹp, ẩm ướt, tường đầy mạng nhện, một cảnh tượng xưa nay chưa từng có đã diễn ra. Ánh sáng đỏ rực của một bó đuốc tẩm dầu rọi lên ba cái đầu người đang chăm chú trên một tấm lụa bạch còn nguyên vẹn lần hồ. Người tù cổ đeo gông, chân vướng xiềng, đang dậm tô nét chữ trên tấm lụa trắng căng phẳng trên mảnh ván.

Ông Huấn Cao đỡ viên quản ngục đứng dậy, đĩnh đạc bảo:
— Ở đây lẫn lộn. Ta khuyên thầy Quản nên thay chốn ở đi. Chỗ này không phải là nơi để treo một bức lụa trắng với những nét chữ vuông tươi tắn nó nói lên những cái hoài bão tung hoành của một đời con người. Thầy hãy thoát khỏi cái nghề này đi đã, rồi hãy nghĩ đến chuyện chơi chữ. Ở đây, khó giữ thiên lương cho lành vững và rồi cũng đến nhem nhuốc mất cái đời lương thiện đi.

Ngục quan cảm động, vái người tù một vái, chắp tay nói một câu mà dòng nước mắt rỉ vào kẽ miệng làm cho nghẹn ngào: "Kẻ mê muội này xin bái lĩnh".
    """

    private const val TRUYEN_KIEU_SAMPLE = """
Chương 1: Trăm Năm Trong Cõi Người Ta

Trăm năm trong cõi người ta,
Chữ tài chữ mệnh khéo là ghét nhau.
Trải qua một cuộc bể dâu,
Những điều trông thấy mà đau đớn lòng.
Lạ gì bỉ sắc tư phong,
Trời xanh quen thói má hồng đánh ghen.
Cảo thơm lần giở trước đèn,
Phong tình cổ lục còn truyền sử xanh.

Đầu lòng hai ả tố nga,
Thúy Kiều là chị, em là Thúy Vân.
Mai cốt cách, tuyết tinh thần,
Mỗi người một vẻ, mười phân vẹn mười.
Vân xem trang trọng khác vời,
Khuôn trăng đầy đặn, nét ngài nở nang.
Hoa cười ngọc thốt đoan trang,
Mây thua nước tóc, tuyết nhường màu da.

Chương 2: Cảnh Ngày Xuân

Ngày xuân con én đưa thoi,
Thiều quang chín chục đã ngoài sáu mươi.
Cỏ non xanh tận chân trời,
Cành lê trắng điểm một vài bông hoa.
Thanh minh trong tiết tháng ba,
Lễ là tảo mộ, hội là đạp thanh.
Gần xa nô nức yến anh,
Chị em sắm sửa bộ hành chơi xuân.
    """

    private const val LAO_HAC_SAMPLE = """
Chương 1: Con Vàng Của Lão Hạc

Lão Hạc thổi cái mồi rơm, châm vào điếu thuốc lào. Lão kéo một hơi thật dài, rồi thong thả thở khói ra, đôi mắt già nua nheo lại nhìn ra mảnh vườn nhỏ đầy nắng chiều.

Con chó Vàng nằm cuộn tròn dưới chân phản gỗ, thỉnh thoảng lại ngước đôi mắt ướt át nhìn lão như hiểu hết nỗi niềm u uất của người chủ già cô độc. Từ ngày thằng con trai lão phẫn chí đi đồn điền cao su biền biệt mấy năm trời chưa về, lão chỉ còn có con Vàng làm bạn sớm hôm. Lão gọi nó là Cậu Vàng, ăn gì cũng chia cho nó vào một cái bát gỗ riêng như người bà bế cháu.

Chương 2: Tấm Lòng Người Cha Già

Hôm sau lão Hạc sang nhà tôi. Vừa thấy tôi, lão báo ngay:
— Cậu Vàng đi đời rồi, ông giáo ạ!
— Cụ bán rồi?
— Bán rồi! Họ vừa bắt xong.

Lão cố làm ra vẻ vui vẻ. Nhưng trông lão cười như mếu và đôi mắt lão ầng ậng nước. Mặt lão đột nhiên co rúm lại. Những vết nhăn xô lại với nhau, ép cho nước mắt chảy ra. Cái đầu lão ngoẹo về một bên và cái miệng móm mém của lão mếu như con nít. Lão hu hu khóc...

— Khốn nạn... Ông giáo ơi! Nó có biết gì đâu! Nó thấy tôi gọi thì chạy ngay về, vẫy đuôi mừng. Tôi cho nó ăn cơm. Nó đang ăn thì thằng Mục nấp trong nhà, ngay đằng sau nó, tóm lấy hai cẳng sau nó dốc ngược nó lên. Cứ thế là thằng Mục với thằng Xiên, hai thằng chúng nó chỉ loay hoay một lúc đã trói chặt cả bốn chân nó lại. Bấy giờ cu cậu mới biết là cu cậu chết! Này! Ông giáo ạ! Cái giống nó cũng khôn! Nó cứ làm in như nó trách tôi; nó kêu ư ử, nhìn tôi, như muốn bảo tôi rằng: "A! Lão già tệ lắm! Tôi ăn ở với lão như thế mà lão xử với tôi như thế này à?".

Tôi an ủi lão, nhưng chính lòng tôi cũng nghẹn đắng. Cuộc đời quả thật cứ mỗi ngày một thêm đáng buồn, nhưng khi nhìn thấu tấm lòng hy sinh giữ trọn mảnh vườn cho con và giữ trọn lòng tự trọng không nhận không của ai một đồng xu nào của lão Hạc, tôi mới hiểu vẻ đẹp thanh cao ẩn giấu dưới manh áo rách nát ấy.
    """

    private const val TAT_DEN_SAMPLE = """
Chương 1: Buổi Sáng Làng Đông Xá

Mặt trời mới mọc chưa được bao lâu, sương sớm còn vương trên ngọn tre đầu đình làng Đông Xá mà tiếng trống thúc sưu thuế đã gõ liên hồi như giục giã khắp xóm trong xóm ngoài. Tiếng ốc, tiếng tù và, tiếng thét tháo của bọn cai lệ, tuần đinh vang động cả một góc quê nghèo xơ xác.

Trong căn lều tranh tối tăm ẩm thấp, chị Dậu ngồi bên rổ khoai luộc nguội ngắt, vừa nhìn chồng đang rên rỉ trên chõng tre vì trận đòn đình hôm qua, vừa lo thắt ruột cho suất sưu còn thiếu. Cái Tí ôm đứa em nhỏ ngồi nép vào góc cột, đôi mắt tròn xoe sợ hãi nhìn ra phía cổng tre mỗi khi có tiếng chó sủa dữ dội ngoài ngõ.

Chương 2: Tức Nước Vỡ Bờ

Bát cháo hành nóng hổi vừa bưng đến cạnh chõng, anh Dậu chưa kịp húp một ngụm cho lại sức thì tên cai lệ và tên người nhà lý trưởng đã sầm sập tiến vào với những roi song, tay thước và dây thừng.

Chị Dậu thiết tha van xin bằng giọng run rẩy nhưng bọn chúng vẫn sấn sổ lao tới định trói nghiến người chồng ốm yếu dở sống dở chết. Giữa cơn tuyệt vọng cùng cực, sức mạnh tiềm tàng của người phụ nữ thương chồng thương con bỗng bùng lên dữ dội:
— Chồng tôi đau ốm, ông không được phép hành hạ!

Nghiến hai hàm răng, chị Dậu túm ngay lấy cổ áo tên cai lệ, ấn dúi ra cửa. Sức lẻo khẻo của anh chàng nghiện chạy không kịp với sức xô đẩy của người đàn bà lực điền, hắn ngã chỏng quèo trên mặt đất, miệng vẫn nham nhảm thét trói vợ chồng kẻ thiếu sưu.
    """

    private const val MEDITATIONS_VI_SAMPLE = """
Chương 1: Sự Bình Thản Nội Tâm

Mỗi buổi sáng khi thức dậy, hãy tự nhủ với lòng mình: Hôm nay ta sẽ gặp những kẻ hay xen vào chuyện người khác, những kẻ vô ơn, ngạo mạn, dối trá, đố kỵ và ích kỷ. Tất cả những thói tật ấy xảy đến với họ chỉ vì họ không phân biệt được điều gì thực sự là thiện và điều gì là ác. Còn ta, khi đã thấu hiểu bản chất của điều thiện là vẻ đẹp tinh thần, bản chất của cái xấu là sự mê muội, thì không ai trong số họ có thể làm tổn hại đến phẩm giá bên trong của ta được.

Con người thường tìm kiếm những chốn ẩn dật nơi thôn dã, bờ biển hay núi cao để nghỉ ngơi. Nhưng chẳng có nơi trú ẩn nào yên bình và tĩnh lặng hơn chính tâm hồn của con người — nhất là đối với người có sẵn bên trong mình những tư tưởng trong sáng, mà chỉ cần nhìn vào đó là lập tức tìm thấy sự thư thái hoàn toàn. Hãy thường xuyên trao cho mình kỳ nghỉ ngắn ngủi ấy, và làm mới lại bản thân.

Chương 2: Sống Trọn Vẹn Trong Hiện Tại

Đừng để tâm trí bị khuấy động bởi bức tranh toàn cảnh về cả cuộc đời phía trước. Đừng tự chất chồng lên vai mình mọi biến cố có thể xảy đến trong tương lai, mà thay vào đó, trước mỗi hoàn cảnh hiện tại, hãy chỉ tự hỏi: "Trong việc này, có điều gì là thực sự không thể chịu đựng nổi và không thể vượt qua được?".

Hãy nhớ rằng mỗi người chúng ta chỉ sống trong khoảnh khắc hiện tại nhỏ bé này; phần đời đã qua đã thuộc về quá khứ, còn tương lai vẫn chưa hiển lộ. Hạnh phúc của đời người phụ thuộc vào phẩm chất của những suy nghĩ mà bạn nuôi dưỡng mỗi ngày. Vì vậy, hãy giữ cho tâm trí mình giống như trang giấy sạch và ngọn lửa ấm: đón nhận mọi nghịch cảnh rồi chuyển hóa tất cả thành ánh sáng và sự minh triết.
    """
}
