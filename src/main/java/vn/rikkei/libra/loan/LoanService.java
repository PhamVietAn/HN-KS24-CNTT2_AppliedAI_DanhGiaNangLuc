package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.common.BadRequestException;
import vn.rikkei.libra.common.BusinessException;
import vn.rikkei.libra.common.ResourceNotFoundException;

@Service
@Transactional
public class LoanService {

    /** Mỗi lượt mượn được giữ sách 14 ngày. */
    public static final int LOAN_DAYS = 14;
    /** Mỗi lần gia hạn thêm 7 ngày, tối đa 2 lần. */
    public static final int RENEW_DAYS = 7;
    public static final int MAX_RENEW = 2;
    /** Phí trễ hạn mỗi ngày (đồng). */
    public static final long LATE_FEE_PER_DAY = 5_000L;

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;

    public LoanService(LoanRepository loanRepository, BookRepository bookRepository) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
    }

    public LoanResponse borrow(CreateLoanRequest req) {
        Book book = bookRepository.findById(req.bookId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sách id=" + req.bookId()));
        if (book.getAvailableCopies() <= 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "NO_COPY_AVAILABLE", "Sách đã được mượn hết");
        }
        book.setAvailableCopies(book.getAvailableCopies() - 1);
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(req.readerEmail().trim().toLowerCase());
        LocalDate today = LocalDate.now();
        loan.setBorrowedAt(today);
        loan.setDueDate(today.plusDays(LOAN_DAYS));
        return LoanResponse.from(loanRepository.save(loan));
    }

    public LoanResponse returnBook(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        loan.setReturnedAt(LocalDate.now());
        Book book = loan.getBook();
        book.setAvailableCopies(book.getAvailableCopies() + 1);
        return LoanResponse.from(loan);
    }

    // ---- Mục 4.2.1: gia hạn ----

    public LoanResponse renew(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        LocalDate today = LocalDate.now();
        if (loan.getDueDate().isBefore(today)) {
            throw new BusinessException(HttpStatus.CONFLICT, "OVERDUE", "Lượt mượn đã quá hạn, không thể gia hạn");
        }
        int count = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        if (count >= MAX_RENEW) {
            throw new BusinessException(HttpStatus.CONFLICT, "RENEW_LIMIT", "Đã gia hạn tối đa " + MAX_RENEW + " lần");
        }
        loan.setDueDate(loan.getDueDate().plusDays(RENEW_DAYS));
        loan.setRenewCount(count + 1);
        return LoanResponse.from(loan);
    }

    // ---- Mục 4.2.2: lượt mượn của một bạn đọc ----

    @Transactional(readOnly = true)
    public List<ReaderLoanResponse> readerLoans(String email, String statusParam) {
        LoanStatus filter = null;
        if (statusParam != null && !statusParam.isBlank()) {
            try {
                filter = LoanStatus.valueOf(statusParam.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("status phải là ACTIVE, OVERDUE hoặc RETURNED");
            }
        }
        LocalDate today = LocalDate.now();
        String normalized = email == null ? "" : email.trim();
        List<ReaderLoanResponse> result = new ArrayList<>();
        for (Loan l : loanRepository.findByReaderEmail(normalized)) {
            ReaderLoanResponse r = toReaderLoan(l, today);
            if (filter == null || r.status() == filter) {
                result.add(r);
            }
        }
        return result;
    }

    static ReaderLoanResponse toReaderLoan(Loan l, LocalDate today) {
        LoanStatus status;
        long overdueDays;
        if (l.getReturnedAt() != null) {
            status = LoanStatus.RETURNED;
            overdueDays = Math.max(0, ChronoUnit.DAYS.between(l.getDueDate(), l.getReturnedAt()));
        } else if (l.getDueDate().isBefore(today)) {
            status = LoanStatus.OVERDUE;
            overdueDays = ChronoUnit.DAYS.between(l.getDueDate(), today);
        } else {
            status = LoanStatus.ACTIVE;
            overdueDays = 0;
        }
        return new ReaderLoanResponse(l.getId(), l.getBook().getId(), l.getBook().getTitle(),
                l.getBorrowedAt(), l.getDueDate(), l.getReturnedAt(), l.getRenewCount(),
                status, overdueDays, overdueDays * LATE_FEE_PER_DAY);
    }
}
