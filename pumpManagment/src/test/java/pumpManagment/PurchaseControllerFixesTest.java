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
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import pumpManagment.Entity.ApiResponse;
import pumpManagment.Entity.DayClosing;
import pumpManagment.Entity.MoneyDetailsDto;
import pumpManagment.Entity.moneyDetails;
import pumpManagment.Entity.xpdailystock;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;

import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class PurchaseControllerFixesTest {

    @InjectMocks
    private PurchaseController purchaseController;

    @Mock private XpdailystockRepository xpdailystockRepository;
    @Mock private moneyDetailsRepository MoneyDetailsRepository;
    @Mock private DailyskockRepository dailyskockRepository;
    @Mock private UserRepository userRepository;
    @Mock private JdbcTemplate jdbcTemplate;
    @Mock private DayClosingRepository dayClosingRepository;
    @Mock private PetrolSellRepository petrolSellRepository;
    @Mock private DieselSellRepository dieselSellRepository;
    @Mock private XpPetorlRepository xpPetorlRepository;
    @Mock private powerDieselRepository powerDieselRepository;

    private DAOUser employee;

    @Before
    public void setUp() {
        employee = new DAOUser();
        employee.setId(22L);
        employee.setUsername("Mahendra");
        employee.setRole("EMPLOYEE");
        employee.setPumpId(1L);
        when(userRepository.findByUsername("Mahendra")).thenReturn(employee);
        when(userRepository.findById(22L)).thenReturn(Optional.of(employee));
        when(userRepository.findByPumpId(1L)).thenReturn(Collections.singletonList(employee));
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void saveXPPetrolStock_UpdatesExistingStockUsingXpGetter() {
        xpdailystock input = new xpdailystock();
        input.setDate("2026-04-10");
        input.setUserId("22");
        input.setXp_ugadto_stock(1234.5);

        xpdailystock existing = new xpdailystock();
        existing.setId(7);
        existing.setDate("2026-04-10");
        existing.setUserId("22");
        existing.setXp_ugadto_stock(100.0);

        when(xpdailystockRepository.findByDateAndUserId("2026-04-10", "22")).thenReturn(Optional.of(existing));

        ResponseEntity<ApiResponse> resp = purchaseController.saveXPPetrolStock(input);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals(1234.5, existing.getXp_ugadto_stock(), 0.01);
        verify(xpdailystockRepository, times(1)).save(existing);
    }

    @Test
    public void saveOrUpdateMoneyDetails_UpdatesExistingByDateAndUserId() {
        moneyDetails existing = new moneyDetails();
        existing.setId(5L);
        existing.setDate("2026-04-10");
        existing.setUserId("22");
        existing.setTotalCase(500);

        when(MoneyDetailsRepository.findByDateAndUserId("2026-04-10", "22"))
                .thenReturn(Collections.singletonList(existing));
        when(MoneyDetailsRepository.save(any(moneyDetails.class))).thenAnswer(inv -> inv.getArgument(0));

        MoneyDetailsDto dto = new MoneyDetailsDto();
        dto.setDate("2026-04-10");
        dto.setUserId("22");
        dto.setNote("Updated cash");
        dto.setTotalCaseCase(2500);
        dto.setDenominations(Collections.emptyList());

        ResponseEntity<ApiResponse> resp = purchaseController.saveOrUpdateMoneyDetails(dto);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals(Integer.valueOf(2500), existing.getTotalCase());
        verify(MoneyDetailsRepository, times(1)).save(existing);
    }

    @Test
    public void getPetrolStock_UsesParameterizedJdbcFallback() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "Mahendra", "pw", Collections.singletonList(new SimpleGrantedAuthority("EMPLOYEE"))
                )
        );
        when(dailyskockRepository.findOpenstockByDateAndUserId("2026-04-10", "22"))
                .thenReturn(Collections.emptyList());
        when(jdbcTemplate.query(contains("openstock"), any(Object[].class), any(RowMapper.class)))
                .thenReturn(Collections.singletonList(900.0));

        Map<String, Object> result = purchaseController.getPetrolStock("2026-04-10", "22");
        assertEquals(900.0, ((Number) result.get("petrol")).doubleValue(), 0.01);
        verify(jdbcTemplate).query(contains("?"), any(Object[].class), any(RowMapper.class));
    }

    @Test
    public void saveFuelData_BlocksEmployeeOverrideBypassOnClosedDay() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "Mahendra", "pw", Collections.singletonList(new SimpleGrantedAuthority("EMPLOYEE"))
                )
        );
        DayClosing closed = new DayClosing();
        closed.setBusinessDate("2026-04-10");
        closed.setUserId("22");
        closed.setStatus("CLOSED");
        when(dayClosingRepository.findByBusinessDateAndUserId("2026-04-10", "22"))
                .thenReturn(Optional.of(closed));

        Map<String, Object> row = new HashMap<>();
        row.put("date", "2026-04-10");
        row.put("user_id", "22");
        row.put("pump", "Pump 1");
        row.put("open_meter", "100");
        row.put("close_meter", "150");
        row.put("testing", "0");
        row.put("rate", "100");

        Map<String, Object> payload = new HashMap<>();
        payload.put("petrolInputData", Collections.singletonList(row));
        payload.put("overrideReason", "Employee trying to bypass lock");

        ResponseEntity<ApiResponse> resp = purchaseController.saveFuelData(payload);
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        assertTrue(resp.getBody().getMessage().contains("closed"));
    }

    @Test
    public void getShiftSalesReport_ResolvesOperatorNameWhenEmployeeNameBlank() {
        employee.setFirstName("Shree Harsiddhi KSK");
        employee.setLastName("Mahendra Thakor");

        pumpManagment.Entity.PetrolSell row = new pumpManagment.Entity.PetrolSell();
        row.setDate("2026-07-08");
        row.setUserId("22");
        row.setPump("Petrol nozzle 1");
        row.setShift("Morning");
        row.setEmployeeName(""); // blank as in historical DB rows
        row.setOpen_meter("857647");
        row.setClose_meter("858238");
        row.setTesting("5");
        row.setTotal("586");
        row.setPetrol_ltr("591");
        row.setRate("101.96");
        row.setTotal_sell("59748.56");

        when(petrolSellRepository.findByDateAndUserId("2026-07-08", "22"))
                .thenReturn(Collections.singletonList(row));

        ResponseEntity<Map<String, Object>> resp = purchaseController.getShiftSalesReport("2026-07-08", "22", "Morning");
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) resp.getBody().get("shiftRecords");
        assertEquals(1, records.size());
        assertEquals("Shree Harsiddhi KSK Mahendra Thakor", records.get(0).get("operator"));
        assertEquals(591.0, ((Number) records.get(0).get("meterSale")).doubleValue(), 0.01);
        assertEquals(586.0, ((Number) records.get(0).get("netSale")).doubleValue(), 0.01);
    }
}
