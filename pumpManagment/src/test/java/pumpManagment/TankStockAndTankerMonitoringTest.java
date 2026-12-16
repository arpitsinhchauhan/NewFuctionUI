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
import pumpManagment.Entity.*;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;

import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class TankStockAndTankerMonitoringTest {

    @InjectMocks
    private PurchaseController purchaseController;

    @Mock private UserRepository userRepository;
    @Mock private TankConfigurationRepository tankConfigurationRepository;
    @Mock private DailyskockRepository dailyskockRepository;
    @Mock private DailydieselstockRepository dailydieselstockRepository;
    @Mock private XpdailystockRepository xpdailystockRepository;
    @Mock private PowerdieseldailystockRepository powerdieseldailystockRepository;
    @Mock private PetrolSellRepository petrolSellRepository;
    @Mock private DieselSellRepository dieselSellRepository;
    @Mock private XpPetorlRepository xpPetorlRepository;
    @Mock private powerDieselRepository powerDieselRepository;
    @Mock private DipStockRepository dipStockRepository;
    @Mock private extraDipStockRepository extraDipStockRepository;
    @Mock private JdbcTemplate jdbcTemplate;

    private DAOUser manager;

    @Before
    public void setUp() {
        manager = new DAOUser();
        manager.setId(22L);
        manager.setUsername("narayansinh");
        manager.setRole("PUMP_MANAGER");
        manager.setPumpId(6L);
        manager.setPetrol_nozzle("3");
        manager.setDiesel_nozzle("3");

        DAOUser emp = new DAOUser();
        emp.setId(24L);
        emp.setUsername("mahendra");
        emp.setRole("EMPLOYEE");
        emp.setPumpId(6L);
        emp.setManagerId(22L);

        when(userRepository.findById(22L)).thenReturn(Optional.of(manager));
        when(userRepository.findByUsername("narayansinh")).thenReturn(manager);
        when(userRepository.findByPumpId(6L)).thenReturn(Arrays.asList(manager, emp));

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("narayansinh", "pw",
                        Collections.singletonList(new SimpleGrantedAuthority("PUMP_MANAGER")))
        );
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cumulativeLedgerMatchesRealPetrolAndDieselMathAndPopulatesTankerInfo() {
        TankConfiguration pCfg = new TankConfiguration(6L, "petrol", "Petrol Tank", 20000.0, 3000.0, 6000.0);
        pCfg.setId(3L);
        TankConfiguration dCfg = new TankConfiguration(6L, "diesel", "Diesel Tank", 20000.0, 3000.0, 6000.0);
        dCfg.setId(4L);
        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Arrays.asList(pCfg, dCfg));
        when(tankConfigurationRepository.findFirstByPumpIdAndFuelType(6L, "petrol")).thenReturn(Optional.of(pCfg));
        when(tankConfigurationRepository.findFirstByPumpIdAndFuelType(6L, "diesel")).thenReturn(Optional.of(dCfg));

        // 1. Baseline 2026-07-05
        when(jdbcTemplate.query(contains("FROM dailystock"), any(Object[].class), any(RowMapper.class)))
                .thenReturn(Collections.singletonList(new Object[]{"2026-07-05", 5274.0}));
        when(jdbcTemplate.query(contains("FROM dailydieselstock"), any(Object[].class), any(RowMapper.class)))
                .thenReturn(Collections.singletonList(new Object[]{"2026-07-05", 7808.0}));

        // 2. Purchases: 4000 Petrol (prior range) + 8000 Diesel (prior range), 0 on target today
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql != null && sql.contains("FROM purchase") && sql.contains("date >= ? AND date < ?") && sql.contains("'petrol'")),
                any(Object[].class), eq(Double.class))).thenReturn(4000.0);
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql != null && sql.contains("FROM purchase") && sql.contains("date >= ? AND date < ?") && sql.contains("'diesel'")),
                any(Object[].class), eq(Double.class))).thenReturn(8000.0);

        // 3. Last delivery rows + quantity on delivery date
        when(jdbcTemplate.query(
                argThat((String sql) -> sql != null && sql.contains("FROM purchase") && sql.contains("ORDER BY date DESC")),
                any(Object[].class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    Object[] params = inv.getArgument(1);
                    String fuelArg = String.valueOf(params[params.length - 1]);
                    if ("petrol".equals(fuelArg)) {
                        return Collections.singletonList(new Object[]{"2026-07-07", 4000.0, "GJ01AB1234"});
                    }
                    return Collections.singletonList(new Object[]{"2026-07-07", 8000.0, "GJ01AB1234"});
                });
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql != null && sql.contains("FROM purchase") && sql.contains("date >= ? AND date <= ?") && sql.contains("'petrol'")),
                any(Object[].class), eq(Double.class))).thenReturn(4000.0);
        when(jdbcTemplate.queryForObject(
                argThat((String sql) -> sql != null && sql.contains("FROM purchase") && sql.contains("date >= ? AND date <= ?") && sql.contains("'diesel'")),
                any(Object[].class), eq(Double.class))).thenReturn(8000.0);

        // 4. Net sales prior to 2026-12-16
        when(jdbcTemplate.query(
                argThat((String sql) -> sql != null && sql.contains("FROM petrolsell")),
                any(Object[].class), any(RowMapper.class))).thenReturn(Collections.singletonList(2621.0));
        when(jdbcTemplate.query(
                argThat((String sql) -> sql != null && sql.contains("FROM dieselsell")),
                any(Object[].class), any(RowMapper.class))).thenReturn(Collections.singletonList(7237.0));

        // 5. Latest dip reference
        when(jdbcTemplate.query(
                argThat((String sql) -> sql != null && sql.contains("FROM dip") && sql.contains("pvalue")),
                any(Object[].class), any(RowMapper.class))).thenReturn(Collections.singletonList(new Object[]{"2026-07-08", 6434.26, "71"}));
        when(jdbcTemplate.query(
                argThat((String sql) -> sql != null && sql.contains("FROM dip") && sql.contains("dvalue")),
                any(Object[].class), any(RowMapper.class))).thenReturn(Collections.singletonList(new Object[]{"2026-07-08", 8078.58, "84"}));

        ResponseEntity<List<TankStockDTO>> resp = purchaseController.getCurrentTankStock("2026-12-16", "22");
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        List<TankStockDTO> tanks = resp.getBody();
        assertNotNull(tanks);
        assertEquals(2, tanks.size());

        TankStockDTO petrol = tanks.get(0);
        assertEquals(6653.0, petrol.getCurrentStock(), 0.01); // 5274 + 4000 - 2621
        assertEquals(13347.0, petrol.getAvailableSpace(), 0.01);
        assertEquals("NORMAL", petrol.getStatus());
        assertFalse(petrol.isNeedsTanker());
        assertEquals("2026-07-07", petrol.getLastDeliveryDate());
        assertEquals(4000.0, petrol.getLastDeliveryQuantity(), 0.01);
        assertEquals("2026-07-08", petrol.getLastDipDate());
        assertEquals(6434.26, petrol.getLastDipStock(), 0.01);

        TankStockDTO diesel = tanks.get(1);
        assertEquals(8571.0, diesel.getCurrentStock(), 0.01); // 7808 + 8000 - 7237
        assertEquals(11429.0, diesel.getAvailableSpace(), 0.01);
        assertEquals("NORMAL", diesel.getStatus());
        assertEquals("2026-07-07", diesel.getLastDeliveryDate());
        assertEquals(8000.0, diesel.getLastDeliveryQuantity(), 0.01);
    }

    @Test
    public void salesNormalizeMainPanelAndStandaloneWithoutDoubleDeductingTesting() {
        TankConfiguration pCfg = new TankConfiguration(6L, "petrol", "Petrol Tank", 20000.0, 3000.0, 6000.0);
        pCfg.setId(3L);
        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Collections.singletonList(pCfg));
        when(tankConfigurationRepository.findFirstByPumpIdAndFuelType(6L, "petrol")).thenReturn(Optional.of(pCfg));
        when(dailyskockRepository.findOpenstockByDateAndUserId("2026-12-16", "22")).thenReturn(Collections.singletonList(10000.0));

        // Row 1: MainPanel format (petrol_ltr = gross 908, total = net 903, testing = 5, meters 855611 -> 856519)
        PetrolSell mainPanelRow = new PetrolSell();
        mainPanelRow.setOpen_meter("855611");
        mainPanelRow.setClose_meter("856519");
        mainPanelRow.setTesting("5");
        mainPanelRow.setTotal("903");
        mainPanelRow.setPetrol_ltr("908");

        // Row 2: Standalone report format (total = gross 500, petrol_ltr = net 490, testing = 10, meters 100 -> 600)
        PetrolSell reportRow = new PetrolSell();
        reportRow.setOpen_meter("100");
        reportRow.setClose_meter("600");
        reportRow.setTesting("10");
        reportRow.setTotal("500");
        reportRow.setPetrol_ltr("490");

        when(petrolSellRepository.findByDateAndUserId("2026-12-16", "22")).thenReturn(Arrays.asList(mainPanelRow, reportRow));

        ResponseEntity<List<TankStockDTO>> resp = purchaseController.getCurrentTankStock("2026-12-16", "22");
        TankStockDTO petrol = resp.getBody().get(0);

        assertEquals(1408.0, petrol.getSalesQuantity(), 0.01); // 908 + 500 gross
        assertEquals(15.0, petrol.getTestingQuantity(), 0.01); // 5 + 10
        assertEquals(1393.0, petrol.getNetSalesQuantity(), 0.01); // 903 + 490 net
        assertEquals(8607.0, petrol.getCurrentStock(), 0.01); // 10000 - 1393
    }

    @Test
    public void multipleTanksAllocateIndependentlyAndComputeBoundedRefill() {
        TankConfiguration pTank1 = new TankConfiguration(6L, "petrol", "Petrol Tank 1", 20000.0, 3000.0, 6000.0);
        pTank1.setId(10L);
        TankConfiguration pTank2 = new TankConfiguration(6L, "petrol", "Petrol Tank 2", 10000.0, 1500.0, 3500.0);
        pTank2.setId(11L);
        TankConfiguration dTank1 = new TankConfiguration(6L, "diesel", "Diesel Tank 1", 20000.0, 3000.0, 6000.0);
        dTank1.setId(12L);

        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Arrays.asList(pTank1, pTank2, dTank1));
        when(dailyskockRepository.findOpenstockByDateAndUserId("2026-12-16", "22")).thenReturn(Collections.singletonList(9000.0));
        when(dailydieselstockRepository.findOpenstockByDateAndUserId("2026-12-16", "22")).thenReturn(Collections.singletonList(15000.0));

        ResponseEntity<List<TankStockDTO>> resp = purchaseController.getCurrentTankStock("2026-12-16", "22");
        List<TankStockDTO> tanks = resp.getBody();
        assertEquals(3, tanks.size());

        // Tank 1 (20k of 30k = 2/3 of 9000 = 6000 <= warning 6000 -> WARNING)
        TankStockDTO t1 = tanks.get(0);
        assertEquals("Petrol Tank 1", t1.getTankName());
        assertEquals(6000.0, t1.getCurrentStock(), 0.01);
        assertEquals(14000.0, t1.getAvailableSpace(), 0.01);
        assertEquals("WARNING", t1.getStatus());
        assertTrue(t1.isNeedsTanker());
        assertEquals(14000.0, t1.getRecommendedRefillQuantity(), 0.01);

        // Tank 2 (10k of 30k = 1/3 of 9000 = 3000 <= warning 3500 -> WARNING)
        TankStockDTO t2 = tanks.get(1);
        assertEquals("Petrol Tank 2", t2.getTankName());
        assertEquals(3000.0, t2.getCurrentStock(), 0.01);
        assertEquals(7000.0, t2.getAvailableSpace(), 0.01);
        assertEquals("WARNING", t2.getStatus());
        assertTrue(t2.isNeedsTanker());
        assertEquals(7000.0, t2.getRecommendedRefillQuantity(), 0.01);

        // Diesel Tank 1 untouched (15000 -> NORMAL, no tanker needed)
        TankStockDTO d1 = tanks.get(2);
        assertEquals("Diesel Tank 1", d1.getTankName());
        assertEquals(15000.0, d1.getCurrentStock(), 0.01);
        assertEquals("NORMAL", d1.getStatus());
        assertFalse(d1.isNeedsTanker());
        assertEquals(0.0, d1.getRecommendedRefillQuantity(), 0.01);
    }

    @Test
    public void negativeStockFlagsValidationIssueAndClampsAvailableSpaceToCapacity() {
        TankConfiguration pCfg = new TankConfiguration(6L, "petrol", "Petrol Tank", 20000.0, 3000.0, 6000.0);
        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Collections.singletonList(pCfg));
        when(dailyskockRepository.findOpenstockByDateAndUserId("2026-12-16", "22")).thenReturn(Collections.singletonList(0.0));

        PetrolSell sell = new PetrolSell();
        sell.setPetrol_ltr("500");
        sell.setTotal("500");
        when(petrolSellRepository.findByDateAndUserId("2026-12-16", "22")).thenReturn(Collections.singletonList(sell));

        ResponseEntity<List<TankStockDTO>> resp = purchaseController.getCurrentTankStock("2026-12-16", "22");
        TankStockDTO petrol = resp.getBody().get(0);

        assertEquals(-500.0, petrol.getCurrentStock(), 0.01);
        assertEquals("DATA_INCONSISTENT", petrol.getStatus());
        assertTrue(petrol.isDataInconsistent());
        assertNotNull(petrol.getValidationError());
        assertEquals(20000.0, petrol.getAvailableSpace(), 0.01); // NEVER 20500
        assertTrue(petrol.getRecommendedRefillQuantity() <= petrol.getCapacity());
    }

    @Test
    public void dipReconciliationCalculatesLossGainCorrectly() {
        TankConfiguration pCfg = new TankConfiguration(6L, "petrol", "Petrol Tank", 20000.0, 3000.0, 6000.0);
        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Collections.singletonList(pCfg));
        when(dailyskockRepository.findOpenstockByDateAndUserId("2026-12-16", "22")).thenReturn(Collections.singletonList(6653.0));

        DipStock dip = new DipStock();
        dip.setDate("2026-12-16");
        dip.setUserId("22");
        dip.setPetroldip("71");
        dip.setPvalue(6434.26);
        when(dipStockRepository.findByUserIdAndDate("22", "2026-12-16")).thenReturn(Collections.singletonList(dip));

        ResponseEntity<List<TankStockDTO>> resp = purchaseController.getCurrentTankStock("2026-12-16", "22");
        TankStockDTO petrol = resp.getBody().get(0);

        assertEquals(6434.26, petrol.getPhysicalStock(), 0.01);
        assertEquals("71", petrol.getDipMm());
        assertEquals(-218.74, petrol.getLossGain(), 0.01);
    }

    @Test
    public void saveAndDeactivateMultiTankConfigurationsEnforcesMinimumRequiredTank() {
        TankConfiguration t1 = new TankConfiguration(6L, "petrol", "Petrol Tank 1", 20000.0, 3000.0, 6000.0);
        t1.setId(10L);
        TankConfiguration t2 = new TankConfiguration(6L, "petrol", "Petrol Tank 2", 15000.0, 2000.0, 5000.0);
        t2.setId(11L);

        when(tankConfigurationRepository.findById(10L)).thenReturn(Optional.of(t1));
        when(tankConfigurationRepository.findById(11L)).thenReturn(Optional.of(t2));
        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Arrays.asList(t1, t2));
        when(tankConfigurationRepository.save(any(TankConfiguration.class))).thenAnswer(inv -> inv.getArgument(0));

        // Deactivate second petrol tank -> allowed
        ResponseEntity<ApiResponse> deact2 = purchaseController.deactivateTankConfiguration(11L, "22");
        assertEquals(HttpStatus.OK, deact2.getStatusCode());
        assertFalse(t2.isActive());

        // Attempt to deactivate last active petrol tank -> blocked
        when(tankConfigurationRepository.findByPumpIdAndActiveTrue(6L)).thenReturn(Collections.singletonList(t1));
        ResponseEntity<ApiResponse> deact1 = purchaseController.deactivateTankConfiguration(10L, "22");
        assertEquals(HttpStatus.BAD_REQUEST, deact1.getStatusCode());
    }
}
