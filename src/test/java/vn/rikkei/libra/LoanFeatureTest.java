package vn.rikkei.libra;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.loan.Loan;
import vn.rikkei.libra.loan.LoanRepository;

/**
 * Test Mục 4.1 (B1–B3) và 4.2 trên dữ liệu data.sql.
 * @Transactional: mỗi test rollback, không ảnh hưởng nhau.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LoanFeatureTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    LoanRepository loanRepository;

    private final LocalDate today = LocalDate.now();

    // ---------- 4.1 ----------

    @Test
    void b1_timTheoTenSachVaTacGia_khongPhanBietHoaThuong() throws Exception {
        mvc.perform(get("/api/books").param("keyword", "holmes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("Sherlock Holmes Toàn Tập"));
        mvc.perform(get("/api/books").param("keyword", "HAWKING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].author").value("Stephen Hawking"));
        // Ký tự đại diện của LIKE được hiểu theo nghĩa đen: không sách nào chứa "%" hay "_"
        mvc.perform(get("/api/books").param("keyword", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
        mvc.perform(get("/api/books").param("keyword", "_"))
                .andExpect(jsonPath("$.content", hasSize(0)));
    }

    @Test
    void b2_hanTraBangNgayMuonCong14Ngay() throws Exception {
        mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\": 3, \"readerEmail\": \"test@x.com\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.borrowedAt").value(today.toString()))
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(14).toString()));
    }

    @Test
    void b3_traSachLamSoBanConTang1() throws Exception {
        // Lượt mượn 1 (sách 1, còn 3 bản) chưa trả
        mvc.perform(post("/api/loans/1/return")).andExpect(status().isOk());
        mvc.perform(get("/api/books/1")).andExpect(jsonPath("$.availableCopies").value(4));
        mvc.perform(post("/api/loans/1/return"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));
    }

    // ---------- 4.2.1 gia hạn ----------

    @Test
    void giaHan_cong7Ngay_tangRenewCount_lanThu3BiChan() throws Exception {
        LocalDate due = loanRepository.findById(1L).orElseThrow().getDueDate();
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.dueDate").value(due.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(due.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(2));
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RENEW_LIMIT"));
    }

    @Test
    void giaHan_hanTraDungHomNayVanDuoc() throws Exception {
        Loan loan = loanRepository.findById(1L).orElseThrow();
        loan.setDueDate(today);
        loanRepository.saveAndFlush(loan);
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(7).toString()));
    }

    @Test
    void giaHan_cacMaLoi() throws Exception {
        mvc.perform(post("/api/loans/99999/renew"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        mvc.perform(post("/api/loans/3/renew")) // đã trả
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));
        mvc.perform(post("/api/loans/2/renew")) // quá hạn 6 ngày
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));
    }

    // ---------- 4.2.2 lượt mượn của bạn đọc ----------

    @Test
    void luotMuon_sapTheoDueDate_dungStatusVaPhi() throws Exception {
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].bookTitle").value("Sherlock Holmes Toàn Tập"))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(6))
                .andExpect(jsonPath("$[0].lateFee").value(30000))
                .andExpect(jsonPath("$[1].id").value(1))
                .andExpect(jsonPath("$[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$[1].overdueDays").value(0))
                .andExpect(jsonPath("$[1].lateFee").value(0));
        // Trả muộn 4 ngày
        mvc.perform(get("/api/readers/binh.tran@example.com/loans").param("status", "RETURNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(3))
                .andExpect(jsonPath("$[0].overdueDays").value(4))
                .andExpect(jsonPath("$[0].lateFee").value(20000));
    }

    @Test
    void luotMuon_traSomPhiBang0_hanHomNayLaActive() throws Exception {
        Loan l1 = loanRepository.findById(1L).orElseThrow();
        l1.setDueDate(today);
        Loan l2 = loanRepository.findById(2L).orElseThrow();
        l2.setReturnedAt(l2.getDueDate().minusDays(1));
        loanRepository.saveAndFlush(l1);
        loanRepository.saveAndFlush(l2);
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(jsonPath("$[0].status").value("RETURNED"))
                .andExpect(jsonPath("$[0].overdueDays").value(0))
                .andExpect(jsonPath("$[0].lateFee").value(0))
                .andExpect(jsonPath("$[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$[1].overdueDays").value(0));
    }

    @Test
    void luotMuon_locStatus_statusLa400_banDocMoiMangRong() throws Exception {
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(2));
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "LOST"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
        mvc.perform(get("/api/readers/nobody@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }
}
