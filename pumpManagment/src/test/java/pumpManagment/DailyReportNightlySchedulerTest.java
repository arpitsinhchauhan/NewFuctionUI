package pumpManagment;

import com.mailjet.client.MailjetRequest;
import com.mailjet.client.resource.Email;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.util.ReflectionTestUtils;
import pumpManagment.Entity.*;
import pumpManagment.context.TenantContext;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;
import pumpManagment.sedular.DailyReportNightlyScheduler;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class DailyReportNightlySchedulerTest {

    @Spy
    @InjectMocks
    private DailyReportNightlyScheduler scheduler;

    @Mock private UserRepository userRepository;
    @Mock private DailyReportRepository dailyReportRepository;
    @Mock private PetrolSellRepository petrolSellRepository;
    @Mock private DieselSellRepository dieselSellRepository;
    @Mock private XpPetorlRepository xpPetorlRepository;
    @Mock private powerDieselRepository powerDieselRepository;
    @Mock private OilSellRepository oilSellRepository;
    @Mock private kharchrepository kharchrepository;
    @Mock private TransactionRepository transactionRepository;
    @Mock private jamabakiRepository jamabakiRepository;
    @Mock private loclcreditRepository loclcreditRepository;
    @Mock private moneyDetailsRepository moneyDetailsRepository;
    @Mock private dailytotalRepository dailytotalRepository;
    @Mock private PurchaseController purchaseController;
    @Mock private JdbcTemplate jdbcTemplate;

    private DAOUser manager;
    private DAOUser employee;

    @Before
    public void setUp() throws Exception {
        ReflectionTestUtils.setField(scheduler, "fromEmail", "arpitsinhchauhan634@gmail.com");
        doNothing().when(scheduler).dispatchMailjet(any(MailjetRequest.class), anyString());

        manager = new DAOUser();
        manager.setId(22L);
        manager.setUsername("narayansinh");
        manager.setFirstName("Narayansinh");
        manager.setRole("PUMP_MANAGER");
        manager.setEmail("narayan.chauhan@gmail.com");
        manager.setPumpId(6L);
        manager.setDatabaseName("shree_harsiddhi_ksk_db");
        manager.setActive(true);

        employee = new DAOUser();
        employee.setId(24L);
        employee.setUsername("mahendra");
        employee.setRole("USER");
        employee.setEmail("mahendra@example.com");
        employee.setPumpId(6L);
        employee.setDatabaseName("shree_harsiddhi_ksk_db");
        employee.setActive(true);

        when(jdbcTemplate.query(
                contains("petrol_pump.pumps"),
                any(Object[].class),
                any(RowMapper.class)
        )).thenReturn(Collections.singletonList("Shree Harsiddhi KSK"));
        when(purchaseController.computeRowSalesMetrics(any(), any(), any(), any(), any()))
                .thenCallRealMethod();
    }

    @After
    public void tearDown() {
        TenantContext.clear();
    }

    @Test
    public void scheduledAnnotationConfiguredFor10PmIst() throws Exception {
        Method method = DailyReportNightlyScheduler.class.getMethod("sendNightlyDailyReports");
        Scheduled scheduled = method.getAnnotation(Scheduled.class);
        assertNotNull("@Scheduled annotation must exist", scheduled);
        assertEquals("0 0 22 * * *", scheduled.cron());
        assertEquals("Asia/Kolkata", scheduled.zone());
    }

    @Test
    public void sendsTwoPagePdfWhenDailyReportIsFilled() throws Exception {
        String date = "2026-12-22";
        when(userRepository.findAll()).thenReturn(Arrays.asList(manager, employee));

        PetrolSell p1 = new PetrolSell();
        p1.setDate(date);
        p1.setPump("Pump 1");
        p1.setOpen_meter("1000");
        p1.setClose_meter("1500");
        p1.setTesting("5");
        p1.setTotal("500");
        p1.setPetrol_ltr("495");
        p1.setRate("95.00");
        p1.setTotal_sell("47025.00");
        p1.setUserId("24");
        when(petrolSellRepository.findByDateAndUserId(date, "24")).thenReturn(Collections.singletonList(p1));

        Dieselsell d1 = new Dieselsell();
        d1.setDate(date);
        d1.setPump("Pump 1");
        d1.setOpen_meter("2000");
        d1.setClose_meter("2600");
        d1.setTesting("0");
        d1.setTotal("600");
        d1.setDiesel_ltr("600");
        d1.setRate("90.00");
        d1.setTotal_sell("54000.00");
        d1.setUserId("24");
        when(dieselSellRepository.findByDateAndUserId(date, "24")).thenReturn(Collections.singletonList(d1));

        moneyDetails md = new moneyDetails();
        md.setDate(date);
        md.setFivehundred(100);
        md.setTwohundred(50);
        md.setNote("Shift settled cleanly");
        when(moneyDetailsRepository.findByDateAndUserId(date, "22")).thenReturn(Collections.singletonList(md));

        when(oilSellRepository.findOilsellSumByDate(date, "24")).thenReturn(Collections.singletonList(350.0));
        when(jamabakiRepository.findByDateAndJamaGreaterThan(date, "24"))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{"Ramesh", 5000.0, "Cash deposit"}));
        when(jamabakiRepository.findByDateAndBakiGreaterThan(date, "24"))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{"Suresh", 2000.0, "Credit", "Petrol", "95", "21.05"}));
        when(kharchrepository.findbyDate(date, "24"))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{"Tea & Snacks", 150.0, "Staff"}));
        when(transactionRepository.findbyDate(date, "24"))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{"PAYTM", 25000.0, "SBI"}));
        when(loclcreditRepository.findbyDate(date, "24"))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{1000.0, 1000.0, "IOCL Rebate"}));

        TankStockDTO petrolTank = new TankStockDTO();
        petrolTank.setFuelType("petrol");
        petrolTank.setTankName("MS Tank 1");
        petrolTank.setOpeningStock(10000.0);
        petrolTank.setPurchaseQuantity(0.0);
        petrolTank.setNetSalesQuantity(495.0);
        petrolTank.setCurrentStock(9505.0);
        petrolTank.setDipMm("1250");
        petrolTank.setPhysicalStock(9500.0);
        petrolTank.setLossGain(-5.0);
        petrolTank.setGatt(25.0);
        when(purchaseController.getCurrentTankStock(date, "22"))
                .thenReturn(ResponseEntity.ok(Collections.singletonList(petrolTank)));

        int count = scheduler.processNightlyReportsForDate(date);
        assertEquals(1, count);
        assertEquals("TenantContext must be reset to MASTER_DB after execution",
                TenantContext.MASTER_DB, TenantContext.getCurrentTenant());

        ArgumentCaptor<MailjetRequest> reqCaptor = ArgumentCaptor.forClass(MailjetRequest.class);
        ArgumentCaptor<String> emailCaptor = ArgumentCaptor.forClass(String.class);
        verify(scheduler, times(1)).dispatchMailjet(reqCaptor.capture(), emailCaptor.capture());

        assertEquals("narayan.chauhan@gmail.com", emailCaptor.getValue());

        JSONObject body = new JSONObject(reqCaptor.getValue().getBody());
        assertTrue(body.getString("Subject").contains("Daily Sales & Inventory Report"));
        assertTrue(body.getString("Subject").contains("22/12/2026"));

        JSONArray attachments = body.getJSONArray("Attachments");
        assertEquals(1, attachments.length());
        JSONObject pdfAttachment = attachments.getJSONObject(0);
        assertEquals("application/pdf", pdfAttachment.getString("Content-type"));
        assertEquals("Daily_Report_2026-12-22.pdf", pdfAttachment.getString("Filename"));

        byte[] decodedPdf = Base64.getDecoder().decode(pdfAttachment.getString("content"));
        assertTrue("PDF should be non-empty", decodedPdf.length > 500);
        String pdfHeader = new String(decodedPdf, 0, 5, StandardCharsets.US_ASCII);
        assertEquals("%PDF-", pdfHeader);
    }

    @Test
    public void sendsReminderEmailWhenDailyReportIsNullOrEmpty() throws Exception {
        String date = "2026-12-22";
        when(userRepository.findAll()).thenReturn(Collections.singletonList(manager));

        int count = scheduler.processNightlyReportsForDate(date);
        assertEquals(1, count);
        assertEquals("TenantContext must be reset to MASTER_DB after execution",
                TenantContext.MASTER_DB, TenantContext.getCurrentTenant());

        ArgumentCaptor<MailjetRequest> reqCaptor = ArgumentCaptor.forClass(MailjetRequest.class);
        ArgumentCaptor<String> emailCaptor = ArgumentCaptor.forClass(String.class);
        verify(scheduler, times(1)).dispatchMailjet(reqCaptor.capture(), emailCaptor.capture());

        assertEquals("narayan.chauhan@gmail.com", emailCaptor.getValue());

        JSONObject body = new JSONObject(reqCaptor.getValue().getBody());
        assertTrue(body.getString(Email.SUBJECT).contains("Reminder"));
        assertTrue(body.getString(Email.SUBJECT).contains("22/12/2026"));
        assertTrue(body.getString(Email.TEXTPART).toLowerCase().contains("not filled"));
        assertFalse("Reminder email must not include PDF attachment", body.has(Email.ATTACHMENTS));
    }

    @Test
    public void skipsNonManagersInactiveUsersAndMissingEmails() throws Exception {
        String date = "2026-12-22";

        DAOUser inactiveManager = new DAOUser();
        inactiveManager.setId(30L);
        inactiveManager.setRole("PUMP_MANAGER");
        inactiveManager.setEmail("inactive@example.com");
        inactiveManager.setDatabaseName("some_db");
        inactiveManager.setActive(false);

        DAOUser noEmailManager = new DAOUser();
        noEmailManager.setId(31L);
        noEmailManager.setRole("PUMP_MANAGER");
        noEmailManager.setEmail("   ");
        noEmailManager.setDatabaseName("some_db");
        noEmailManager.setActive(true);

        when(userRepository.findAll()).thenReturn(Arrays.asList(employee, inactiveManager, noEmailManager));

        int count = scheduler.processNightlyReportsForDate(date);
        assertEquals(0, count);
        verify(scheduler, never()).dispatchMailjet(any(MailjetRequest.class), anyString());
    }
}
