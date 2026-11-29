package com.xiaoxin.paperreader.storage

import android.content.Context
import com.xiaoxin.paperreader.model.BookFormat
import com.xiaoxin.paperreader.model.BookItem
import java.io.File

object StarterBooks {

    fun createIfNeeded(context: Context): List<BookItem> {
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val list = mutableListOf<BookItem>()

        val guideFile = File(booksDir, "starter_van_hoc_viet.txt")
        if (!guideFile.exists()) {
            guideFile.writeText(VAN_HOC_SAMPLE.trimIndent(), Charsets.UTF_8)
        }
        list.add(
            BookItem(
                id = "starter-van-hoc",
                title = "Tuyển Tập Truyện Ngắn & Sổ Tay Giấy Mực 12.7",
                author = "Thạch Lam • Nguyễn Tuân • Cẩm Nang E-Ink",
                format = BookFormat.TXT,
                localFilePath = guideFile.absolutePath,
                coverColorHex = "#C8BFA8",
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
                addedAt = System.currentTimeMillis() - 20_000L
            )
        )

        return list
    }

    private const val VAN_HOC_SAMPLE = """
Chương 1: Trải nghiệm đọc như giấy thật trên Xiaoxin Pad Pro 12.7

Chào mừng bạn đến với Giấy Mực 12.7 — ứng dụng đọc sách được thiết kế riêng cho màn hình lớn 12.7 inch tỉ lệ 16:10 của Lenovo Xiaoxin Pad Pro.

Khác với các ứng dụng đọc trên điện thoại vốn cuộn trang liên tục gây mỏi mắt, Giấy Mực 12.7 tái hiện trọn vẹn nhịp điệu tĩnh lặng của một chiếc máy đọc sách E-Ink thực thụ như Kindle Scribe, Kobo Elipsa hay Boox Tab X.

Khi bạn cầm máy theo chiều ngang, màn hình 12.7 inch sẽ tự động mở rộng thành hai trang giấy đối xứng với phần gáy sách đổ bóng nhẹ ở chính giữa — hệt như một cuốn sách bìa cứng đang mở trên bàn gỗ. Khi xoay dọc, ứng dụng tự động thu gọn về một trang giấy khổ lớn thoáng đãng.

Cách thao tác nhanh khi đọc sách:
• Chạm mép trái màn hình (hoặc bấm phím Giảm âm lượng): Lật về trang trước.
• Chạm mép phải màn hình (hoặc bấm phím Tăng âm lượng): Sang trang tiếp theo.
• Chạm vùng giữa màn hình: Mở hoặc ẩn thanh công cụ Giấy & Mực E-Ink.
• Trong mục Giấy & Mực: Bạn có thể tăng giảm độ nhám hạt giấy (Paper Grain), bật đèn nền vàng ấm (ComfortLight) khi đọc khuya, đổi 6 loại giấy mực từ Carta 1200, Kobo Sepia cho tới Giấy Dó Cổ Điển, và bật hiệu ứng nháy làm tươi hạt mực E-Ink.

Hãy thử chạm nhẹ vào mép phải màn hình để bước vào những trang văn kinh điển Việt Nam ngay sau đây.

Chương 2: Hai Đứa Trẻ — Thạch Lam

Tiếng trống thu không trên cái chòi của huyện nhỏ; từng tiếng một vang ra để gọi buổi chiều. Phương tây đỏ rực như lửa cháy và những đám mây ánh hồng như hòn than sắp tàn. Dãy tre làng trước mặt đen lại và cắt hình rõ rệt trên nền trời.

Chiều, chiều rồi. Một chiều êm ả như ru, văng vẳng tiếng ếch nhái kêu ran ngoài đồng ruộng theo gió nhẹ đưa vào. Trong cửa hàng hơi tối, muỗi đã bắt đầu vo ve. Liên ngồi yên lặng bên mấy quả thuốc sơn đen; đôi mắt chị bóng tối ngập đầy dần và cái buồn của buổi chiều quê thấm thía vào tâm hồn ngây thơ của chị; Liên không hiểu sao, nhưng chị thấy lòng buồn man mác trước cái giờ khắc của ngày tàn.

Liên nhìn ra phố. Các nhà đã lên đèn cả rồi, đèn treo trong nhà bác phở Mỹ, đèn hoa kỳ leo lét trong nhà ông Cửu, và đèn dây sáng xanh trong hiệu khách. Những nguồn ánh sáng đều chiếu ra ngoài phố khiến cát lấp lánh từng chỗ và đường mấp mô thêm vì những hòn đá nhỏ một bên sáng một bên tối.

Chợ họp giữa phố đã vãn từ lâu. Người về hết và tiếng ồn ào cũng mất. Trên đất chỉ còn rác rưởi, vỏ bưởi, vỏ thị, lá nhãn và lá mía. Một mùi âm ẩm bốc lên, hơi nóng của ban ngày lẫn mùi cát bụi quen thuộc quá, khiến chị em Liên tưởng là mùi riêng của đất, của quê hương này.

Đêm tối vẫn bao bọc chung quanh, đêm của đất quê, và ngoài kia, đồng ruộng mênh mang và yên lặng. Liên cúi mặt nhìn sạp hàng tre, lắng nghe tiếng khuya khoắt của phố huyện nhỏ đang chờ chuyến tàu đêm từ Hà Nội về qua.

Chương 3: Chữ Người Tử Tù — Nguyễn Tuân

Huấn Cao lạnh lùng chúc mũi gông nặng, khom mình thúc mạnh đầu thang gông xuống thềm đá tảng đánh thuỳnh một cái. Then ngang chiếc gông bị giật mạnh, đập vào cổ năm người sau, làm họ nhăn mặt. Một trận mưa rệp đã làm nền đá xanh nhạt lốm đốm những điểm nâu đen.

Trong đề lao ngày đêm tịch mịch, viên quản ngục vốn là một người biết kính mến khí phách và trọng tài hoa. Giữa chốn cặn bã tù đày, ông vẫn giữ được một sở nguyện cao quý: một ngày kia được treo ở nhà riêng đôi câu đối do chính tay ông Huấn Cao viết. Chữ ông Huấn Cao đẹp lắm, vuông lắm. Có được chữ ông Huấn mà treo là có một vật báu trên đời.

Đêm cuối cùng trong buồng giam chật hẹp, ẩm ướt, tường đầy mạng nhện, đất bừa bãi phân chuột phân gián, một cảnh tượng xưa nay chưa từng có đã diễn ra. Ánh sáng đỏ rực của một bó đuốc tẩm dầu rọi lên ba cái đầu người đang chăm chú trên một tấm lụa bạch còn nguyên vẹn lần hồ.

Khói bốc tỏa cay mắt, họ dụi mắt liên hồi mà vẫn nhìn không chớp vào nét bút đang tung hoành trên mặt lụa trắng tinh. Người tù cổ đeo gông, chân vướng xiềng, đang dậm tô nét chữ trên tấm lụa trắng căng phẳng trên mảnh ván. Người tù viết xong một chữ, viên quản ngục lại vội khúm núm cất những đồng tiền kẽm đánh dấu ô chữ đặt trên phiến lụa óng. Và cái thầy thơ lại gầy gò, thì run run bưng chậu mực.

Ông Huấn Cao đỡ viên quản ngục đứng dậy, đĩnh đạc bảo:
— Ở đây lẫn lộn. Ta khuyên thầy Quản nên thay chốn ở đi. Chỗ này không phải là nơi để treo một bức lụa trắng với những nét chữ vuông tươi tắn nó nói lên những cái hoài bão tung hoành của một đời con người. Thoi mực thầy mua ở đâu mà tốt và thơm quá. Thầy có thấy mùi thơm ở chậu mực bốc lên không?... Tôi bảo thực đấy: thầy Quản nên tìm về nhà quê mà ở đã, thầy hãy thoát khỏi cái nghề này đi đã, rồi hãy nghĩ đến chuyện chơi chữ. Ở đây, khó giữ thiên lương cho lành vững và rồi cũng đến nhem nhuốc mất cái đời lương thiện đi.

Lửa đóm cháy rừng rực, lửa rụng xuống nền đất ẩm phòng giam, tàn lửa tắt nghe xèo xèo. Ba người nhìn bức châm, rồi lại nhìn nhau. Ngục quan cảm động, vái người tù một vái, chắp tay nói một câu mà dòng nước mắt rỉ vào kẽ miệng làm cho nghẹn ngào: "Kẻ mê muội này xin bái lĩnh".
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

Rằng năm Gia Tĩnh triều Minh,
Bốn phương phẳng lặng, hai kinh vững vàng.
Có nhà viên ngoại họ Vương,
Gia tư nghĩ cũng thường thường bậc trung.
Một trai con thứ rốt lòng,
Vương Quan là chữ, nối dòng nho gia.
Đầu lòng hai ả tố nga,
Thúy Kiều là chị, em là Thúy Vân.
Mai cốt cách, tuyết tinh thần,
Mỗi người một vẻ, mười phân vẹn mười.

Vân xem trang trọng khác vời,
Khuôn trăng đầy đặn, nét ngài nở nang.
Hoa cười ngọc thốt đoan trang,
Mây thua nước tóc, tuyết nhường màu da.
Kiều càng sắc sảo, mặn mà,
So bề tài, sắc, lại là phần hơn.
Làn thu thủy, nét xuân sơn,
Hoa ghen thua thắm, liễu hờn kém xanh.
Một, hai nghiêng nước nghiêng thành,
Sắc đành đòi một, tài đành họa hai.

Chương 2: Cảnh Ngày Xuân

Ngày xuân con én đưa thoi,
Thiều quang chín chục đã ngoài sáu mươi.
Cỏ non xanh tận chân trời,
Cành lê trắng điểm một vài bông hoa.
Thanh minh trong tiết tháng ba,
Lễ là tảo mộ, hội là đạp thanh.
Gần xa nô nức yến anh,
Chị em sắm sửa bộ hành chơi xuân.
Dập dìu tài tử, giai nhân,
Ngựa xe như nước, áo quần như nêm.

Ngổn ngang gò đống kéo lên,
Thoi vàng vó rắc tro tiền giấy bay.
Tà tà bóng ngả về tây,
Chị em thơ thẩn dan tay ra về.
Bước dần theo ngọn tiểu khê,
Lần xem phong cảnh có bề thanh thanh.
Nao nao dòng nước uốn quanh,
Dịp cầu nho nhỏ cuối ghềnh bắc ngang.
    """
}
