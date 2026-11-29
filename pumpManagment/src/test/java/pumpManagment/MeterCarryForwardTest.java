package pumpManagment;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import pumpManagment.Entity.*;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;

import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class MeterCarryForwardTest {

    @InjectMocks
    private PurchaseController purchaseController;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PetrolSellRepository petrolSellRepository;

    @Mock
    private DieselSellRepository dieselSellRepository;

    @Mock
    private powerDieselRepository powerDieselRepository;

    @Mock
    private XpPetorlRepository xpPetorlRepository;

    @Mock
    private DayClosingRepository dayClosingRepository;

    private DAOUser emp1;
    private DAOUser emp2;
    private DAOUser emp3;
    private DAOUser manager;

    private DAOUser manager2;
    private DAOUser pump2Emp1;
    private DAOUser pump2Emp2;

    @Before
    public void setUp() {
        MockitoAnnotations.initMocks(this);

        emp1 = new DAOUser();
        emp1.setId(11L);
        emp1.setUsername("emp1");
        emp1.setRole("EMPLOYEE");
        emp1.setPumpId(1L);
        emp1.setManagerId(100L);

        emp2 = new DAOUser();
        emp2.setId(22L);
        emp2.setUsername("emp2");
        emp2.setRole("EMPLOYEE");
        emp2.setPumpId(1L);
        emp2.setManagerId(100L);

        emp3 = new DAOUser();
        emp3.setId(33L);
        emp3.setUsername("emp3");
        emp3.setRole("EMPLOYEE");
        emp3.setPumpId(1L);
        emp3.setManagerId(100L);

        manager = new DAOUser();
        manager.setId(100L);
        manager.setUsername("manager");
        manager.setRole("PUMP_MANAGER");
        manager.setPumpId(1L);

        manager2 = new DAOUser();
        manager2.setId(200L);
        manager2.setUsername("pumpmanager2");
        manager2.setRole("PUMP_MANAGER");
        manager2.setPumpId(2L);

        pump2Emp1 = new DAOUser();
        pump2Emp1.setId(211L);
        pump2Emp1.setUsername("pump2_emp1");
        pump2Emp1.setRole("EMPLOYEE");
        pump2Emp1.setPumpId(2L);
        pump2Emp1.setManagerId(200L);

        pump2Emp2 = new DAOUser();
        pump2Emp2.setId(222L);
        pump2Emp2.setUsername("pump2_emp2");
        pump2Emp2.setRole("EMPLOYEE");
        pump2Emp2.setPumpId(2L);
        pump2Emp2.setManagerId(200L);

        when(userRepository.findById(11L)).thenReturn(Optional.of(emp1));
        when(userRepository.findById(22L)).thenReturn(Optional.of(emp2));
        when(userRepository.findById(33L)).thenReturn(Optional.of(emp3));
        when(userRepository.findById(100L)).thenReturn(Optional.of(manager));
        when(userRepository.findById(200L)).thenReturn(Optional.of(manager2));
        when(userRepository.findById(211L)).thenReturn(Optional.of(pump2Emp1));
        when(userRepository.findById(222L)).thenReturn(Optional.of(pump2Emp2));

        when(userRepository.findByUsername("emp1")).thenReturn(emp1);
        when(userRepository.findByUsername("emp2")).thenReturn(emp2);
        when(userRepository.findByUsername("emp3")).thenReturn(emp3);
        when(userRepository.findByUsername("manager")).thenReturn(manager);
        when(userRepository.findByUsername("pumpmanager2")).thenReturn(manager2);
        when(userRepository.findByUsername("pump2_emp1")).thenReturn(pump2Emp1);
        when(userRepository.findByUsername("pump2_emp2")).thenReturn(pump2Emp2);

        when(userRepository.findByManagerId(100L)).thenReturn(Arrays.asList(emp1, emp2, emp3));
        when(userRepository.findByPumpId(1L)).thenReturn(Arrays.asList(emp1, emp2, emp3, manager));

        when(userRepository.findByManagerId(200L)).thenReturn(Arrays.asList(pump2Emp1, pump2Emp2));
        when(userRepository.findByPumpId(2L)).thenReturn(Arrays.asList(pump2Emp1, pump2Emp2, manager2));
    }

    private void authenticate(String username, String role) {
        Authentication auth = new UsernamePasswordAuthenticationToken(
                username, "pass", Collections.singletonList(new SimpleGrantedAuthority(role)));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    public void testOpeningMeterEndpoint_DoesNotAutoPopulateFromPreviousShiftOrDate() {
        authenticate("emp2", "EMPLOYEE");

        ResponseEntity<Map<String, Object>> response = purchaseController.getOpeningMeterEndpoint(
                "petrol", "Petrol nozzle 1", null, "2026-09-05", null, "Afternoon", null, "22");

        assertNotNull(response);
        assertEquals(200, response.getStatusCodeValue());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(true, body.get("success"));
        assertEquals("", body.get("openingMeter"));
        assertEquals("", body.get("previousClosingMeter"));
        assertEquals(false, body.get("hasPreviousData"));
        verify(petrolSellRepository, never()).findPreviousClosingRecord(anyString(), anyString(), anyInt(), anyInt(), anyList());
    }

    @Test
    public void testIndependentHistoricalEntries_PetrolAndDieselAcceptedWithoutContinuity() {
        authenticate("emp1", "EMPLOYEE");

        String[][] entries = {
                {"2026-11-03", "95", "195"},
                {"2026-11-04", "500", "650"},
                {"2026-11-05", "1000", "1150"}
        };

        for (String[] entry : entries) {
            Map<String, Object> petrolRow = new HashMap<>();
            petrolRow.put("pump", "Petrol nozzle 1");
            petrolRow.put("date", entry[0]);
            petrolRow.put("user_id", "11");
            petrolRow.put("shift", "Morning");
            petrolRow.put("open_meter", entry[1]);
            petrolRow.put("close_meter", entry[2]);
            petrolRow.put("testing", "0");
            petrolRow.put("rate", "96.50");

            Map<String, Object> dieselRow = new HashMap<>();
            dieselRow.put("pump", "Diesel nozzle 1");
            dieselRow.put("date", entry[0]);
            dieselRow.put("user_id", "11");
            dieselRow.put("shift", "Morning");
            dieselRow.put("open_meter", entry[1]);
            dieselRow.put("close_meter", entry[2]);
            dieselRow.put("testing", "0");
            dieselRow.put("rate", "89.00");

            Map<String, Object> payload = new HashMap<>();
            payload.put("petrolInputData", Collections.singletonList(petrolRow));
            payload.put("dieselInputData", Collections.singletonList(dieselRow));

            ResponseEntity<ApiResponse> response = purchaseController.saveFuelData(payload);
            assertEquals(200, response.getStatusCodeValue());
        }

        verify(petrolSellRepository, times(3)).saveAll(anyList());
        verify(dieselSellRepository, times(3)).saveAll(anyList());
    }

    @Test
    public void testSaveValidation_ClosingLessThanOpeningRejected() {
        authenticate("emp1", "EMPLOYEE");

        Map<String, Object> payload = new HashMap<>();
        List<Map<String, Object>> petrolList = new ArrayList<>();
        Map<String, Object> row = new HashMap<>();
        row.put("pump", "Petrol nozzle 1");
        row.put("date", "2026-09-06");
        row.put("user_id", "11");
        row.put("shift", "Morning");
        row.put("open_meter", "2500");
        row.put("close_meter", "2400"); // Invalid: closing < opening
        row.put("testing", "0");
        row.put("rate", "96.50");
        petrolList.add(row);
        payload.put("petrolInputData", petrolList);

        ResponseEntity<ApiResponse> response = purchaseController.saveFuelData(payload);
        assertEquals(400, response.getStatusCodeValue());
        assertTrue(response.getBody().getMessage().contains("must not be less than Opening Meter"));
    }

    @Test
    public void testSaveValidation_EmptyAndInvalidMetersRejected() {
        authenticate("emp1", "EMPLOYEE");

        Map<String, Object> missingClose = new HashMap<>();
        missingClose.put("pump", "Petrol nozzle 1");
        missingClose.put("date", "2026-09-06");
        missingClose.put("user_id", "11");
        missingClose.put("open_meter", "100");
        missingClose.put("close_meter", "");

        Map<String, Object> payload1 = new HashMap<>();
        payload1.put("petrolInputData", Collections.singletonList(missingClose));
        ResponseEntity<ApiResponse> resp1 = purchaseController.saveFuelData(payload1);
        assertEquals(400, resp1.getStatusCodeValue());
        assertTrue(resp1.getBody().getMessage().contains("Closing Meter is required"));

        Map<String, Object> nonNumeric = new HashMap<>();
        nonNumeric.put("pump", "Petrol nozzle 1");
        nonNumeric.put("date", "2026-09-06");
        nonNumeric.put("user_id", "11");
        nonNumeric.put("open_meter", "abc");
        nonNumeric.put("close_meter", "200");

        Map<String, Object> payload2 = new HashMap<>();
        payload2.put("petrolInputData", Collections.singletonList(nonNumeric));
        ResponseEntity<ApiResponse> resp2 = purchaseController.saveFuelData(payload2);
        assertEquals(400, resp2.getStatusCodeValue());
        assertTrue(resp2.getBody().getMessage().contains("Invalid numeric readings"));
    }

    @Test
    public void testSaveValidation_NegativeNumbersRejected() {
        authenticate("emp1", "EMPLOYEE");

        Map<String, Object> payload = new HashMap<>();
        List<Map<String, Object>> petrolList = new ArrayList<>();
        Map<String, Object> row = new HashMap<>();
        row.put("pump", "Petrol nozzle 1");
        row.put("date", "2026-09-06");
        row.put("user_id", "11");
        row.put("shift", "Morning");
        row.put("open_meter", "-100"); // Invalid: negative
        row.put("close_meter", "2400");
        row.put("testing", "0");
        row.put("rate", "96.50");
        petrolList.add(row);
        payload.put("petrolInputData", petrolList);

        ResponseEntity<ApiResponse> response = purchaseController.saveFuelData(payload);
        assertEquals(400, response.getStatusCodeValue());
        assertTrue(response.getBody().getMessage().contains("cannot be negative"));
    }

    @Test
    public void testDayClosingBlocksNormalEmployeeSave() {
        authenticate("emp1", "EMPLOYEE");

        // Given: DayClosing for 2026-09-05 is CLOSED
        DayClosing dayClosing = new DayClosing();
        dayClosing.setStatus("CLOSED");
        dayClosing.setBusinessDate("2026-09-05");
        when(dayClosingRepository.findByBusinessDateAndUserId(eq("2026-09-05"), anyString()))
                .thenReturn(Optional.of(dayClosing));

        Map<String, Object> payload = new HashMap<>();
        List<Map<String, Object>> petrolList = new ArrayList<>();
        Map<String, Object> row = new HashMap<>();
        row.put("pump", "Petrol nozzle 1");
        row.put("date", "2026-09-05");
        row.put("user_id", "11");
        row.put("shift", "Morning");
        row.put("open_meter", "1000");
        row.put("close_meter", "1500");
        petrolList.add(row);
        payload.put("petrolInputData", petrolList);

        ResponseEntity<ApiResponse> response = purchaseController.saveFuelData(payload);
        assertEquals(400, response.getStatusCodeValue());
        assertTrue(response.getBody().getMessage().contains("is closed"));
    }

    @Test
    public void testEditClosingMeter_AllowedIndependentlyWhenSubsequentRecordExists() {
        authenticate("manager", "PUMP_MANAGER");

        PetrolSell updateRequest = new PetrolSell();
        updateRequest.setId(10);
        updateRequest.setDate("2026-09-05");
        updateRequest.setShift("Morning");
        updateRequest.setPump("Petrol nozzle 1");
        updateRequest.setOpen_meter("1000");
        updateRequest.setClose_meter("1550");

        ResponseEntity<ApiResponse> response = purchaseController.updatePetrolsell(updateRequest);
        assertEquals(200, response.getStatusCodeValue());
        verify(petrolSellRepository).save(updateRequest);
    }

    @Test
    public void testEmployeeIsolation_EmployeeCannotViewOtherEmployeeReports() {
        // emp1 (EMPLOYEE, id 11) attempts to query fuel list passing userId 22 (emp2)
        authenticate("emp1", "EMPLOYEE");

        when(petrolSellRepository.findByDateAndUserId(eq("2026-09-06"), eq("11")))
                .thenReturn(Collections.emptyList());

        purchaseController.getPetrolSell("2026-09-06", null, null, "22");

        // Verify that findByDateAndUserId was called with ONLY emp1's id ("11"), ignoring the requested "22"
        verify(petrolSellRepository).findByDateAndUserId("2026-09-06", "11");
        verify(petrolSellRepository, never()).findByDateAndUserId("2026-09-06", "22");
    }
}
