package pumpManagment;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import pumpManagment.Entity.*;
import pumpManagment.controller.DayClosingController;
import pumpManagment.controller.FinancialReportController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;

import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class FinancialAndDayClosingFixTest {

    @InjectMocks
    private DayClosingController dayClosingController;

    @InjectMocks
    private FinancialReportController financialReportController;

    @Mock private DayClosingRepository dayClosingRepository;
    @Mock private DayClosingAuditLogRepository dayClosingAuditLogRepository;
    @Mock private PetrolSellRepository petrolSellRepository;
    @Mock private DieselSellRepository dieselSellRepository;
    @Mock private XpPetorlRepository xpPetorlRepository;
    @Mock private powerDieselRepository powerDieselRepository;
    @Mock private kharchrepository kharchrepository;
    @Mock private TransactionRepository transactionRepository;
    @Mock private jamabakiRepository jamabakiRepository;
    @Mock private OilSellRepository oilSellRepository;
    @Mock private UserRepository userRepository;

    @Mock private customerRepository customerRepository;
    @Mock private PurchaseRepository purchaseRepository;
    @Mock private extraPurchaseRepository extraPurchaseRepository;
    @Mock private OilPurchaseRepository oilPurchaseRepository;
    @Mock private JdbcTemplate jdbcTemplate;

    private DAOUser managerUser;
    private DAOUser employeeUser;

    @Before
    public void setUp() {
        managerUser = new DAOUser();
        managerUser.setId(24L);
        managerUser.setUsername("Narayansinh");
        managerUser.setRole("PUMP_MANAGER");
        managerUser.setPumpId(1L);

        employeeUser = new DAOUser();
        employeeUser.setId(22L);
        employeeUser.setUsername("Mahendra");
        employeeUser.setRole("EMPLOYEE");
        employeeUser.setManagerId(24L);
        employeeUser.setPumpId(1L);
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void validatePreClosing_DetectsOpenXpAndPowerShifts() {
        String date = "2026-04-10";
        String uid = "22";

        PetrolSell p = new PetrolSell();
        p.setOpen_meter("100");
        p.setClose_meter("160");
        p.setTesting("5");
        p.setPetrol_ltr("55");
        p.setShiftStatus("CLOSED");

        xpPetrol xp = new xpPetrol();
        xp.setOpen_meter("50");
        xp.setClose_meter("40"); // invalid: close < open
        xp.setTesting("0");
        xp.setShiftStatus("OPEN");

        when(petrolSellRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.singletonList(p));
        when(dieselSellRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.emptyList());
        when(xpPetorlRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.singletonList(xp));
        when(powerDieselRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.emptyList());
        when(dayClosingRepository.findByBusinessDateAndUserId("2026-04-09", uid))
                .thenReturn(Optional.of(closedRecord("2026-04-09", uid)));

        ResponseEntity<Map<String, Object>> resp = dayClosingController.validatePreClosing(date, uid);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        Map<String, Object> body = resp.getBody();
        assertNotNull(body);
        assertEquals(Boolean.FALSE, body.get("canClose"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) body.get("checks");
        assertNotNull(checks);
        assertFalse((Boolean) checks.get(1).get("passed")); // Shift Closure Verification
        assertFalse((Boolean) checks.get(2).get("passed")); // Meter & Testing Validation (XP close < open)
    }

    @Test
    public void closeDay_IncludesOilSalesAndUsesNetLitres() {
        String date = "2026-04-10";
        String uid = "22";

        PetrolSell p = new PetrolSell();
        p.setOpen_meter("100");
        p.setClose_meter("150");
        p.setTesting("5");
        p.setPetrol_ltr("45"); // net litres = 45 (50 - 5)
        p.setTotal_sell("4500");

        when(dayClosingRepository.findByBusinessDateAndUserId(date, uid)).thenReturn(Optional.empty());
        when(petrolSellRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.singletonList(p));
        when(dieselSellRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.emptyList());
        when(xpPetorlRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.emptyList());
        when(powerDieselRepository.findByDateAndUserId(date, uid)).thenReturn(Collections.emptyList());
        when(oilSellRepository.findOilsellSumByDate(date, uid)).thenReturn(Collections.singletonList(450.0));
        when(kharchrepository.findKharchSumByDate(date, uid)).thenReturn(Collections.singletonList(100.0));
        when(transactionRepository.findAtmSumByDate(date, uid)).thenReturn(Collections.singletonList(1000.0));
        when(jamabakiRepository.findJamaSumByDate(date, uid)).thenReturn(Collections.singletonList(500.0));
        when(jamabakiRepository.findBakiSumByDate(date, uid)).thenReturn(Collections.singletonList(200.0));
        when(dayClosingRepository.save(any(DayClosing.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> payload = new HashMap<>();
        payload.put("businessDate", date);
        payload.put("userId", uid);
        payload.put("closedBy", "Narayansinh");
        payload.put("openingCash", 1000.0);

        ResponseEntity<ApiResponse> resp = dayClosingController.closeDay(payload, new MockHttpServletRequest());
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        DayClosing saved = (DayClosing) resp.getBody().getData();
        assertEquals(45.0, saved.getNetSalesLtr(), 0.01);
        assertEquals(4500.0, saved.getFuelSales(), 0.01);
        assertEquals(450.0, saved.getOilSales(), 0.01);
        assertEquals(4950.0, saved.getTotalSales(), 0.01);
    }

    @Test
    public void reopenDay_BlocksEmployeeRole() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "Mahendra", "pw", Collections.singletonList(new SimpleGrantedAuthority("EMPLOYEE"))
                )
        );
        when(userRepository.findByUsername("Mahendra")).thenReturn(employeeUser);

        Map<String, Object> payload = new HashMap<>();
        payload.put("businessDate", "2026-04-10");
        payload.put("userId", "22");
        payload.put("reason", "Correction");

        ResponseEntity<ApiResponse> resp = dayClosingController.reopenDay(payload, new MockHttpServletRequest());
        assertEquals(HttpStatus.FORBIDDEN, resp.getStatusCode());
    }

    @Test
    public void getChartsData_SumsExpensesFromSummaryWithoutMultiplyingByDays() {
        when(userRepository.findById(24L)).thenReturn(Optional.of(managerUser));
        when(userRepository.findByPumpId(1L)).thenReturn(Collections.singletonList(managerUser));

        List<Object[]> expenseRows = Arrays.asList(
                new Object[]{"2026-04-01", "Tea", 150.0},
                new Object[]{"2026-04-02", "Maintenance", 350.0}
        );
        when(kharchrepository.getExpenseSummaryForUsers(eq("2026-04-01"), eq("2026-04-03"), anyList()))
                .thenReturn(expenseRows);
        doNothing().when(jdbcTemplate).query(anyString(), any(Object[].class), any(RowCallbackHandler.class));

        ResponseEntity<?> resp = financialReportController.getChartsData("24", 1L, "2026-04-01", "2026-04-03");
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertNotNull(body);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> breakdown = (List<Map<String, Object>>) body.get("expenseBreakdown");
        assertEquals(2, breakdown.size());
        double totalBreakdown = breakdown.stream()
                .mapToDouble(m -> ((Number) m.get("amount")).doubleValue())
                .sum();
        assertEquals(500.0, totalBreakdown, 0.01);
    }

    private DayClosing closedRecord(String date, String userId) {
        DayClosing dc = new DayClosing();
        dc.setBusinessDate(date);
        dc.setUserId(userId);
        dc.setStatus("CLOSED");
        return dc;
    }
}
