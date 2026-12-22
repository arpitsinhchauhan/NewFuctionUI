package pumpManagment;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.util.ReflectionTestUtils;
import pumpManagment.Entity.AggregatedDataDTO;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.UserRepository;
import pumpManagment.sedular.DailyFinancialSummaryExcelScheduler;
import pumpManagment.service.DailyFinancialSummaryExcelService;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

public class DailyFinancialSummaryExcelServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private DailyFinancialSummaryExcelService service;
    private File excelFile;
    private UserRepository userRepository;
    private PurchaseController purchaseController;

    @Before
    public void setUp() throws Exception {
        service = new DailyFinancialSummaryExcelService();
        userRepository = mock(UserRepository.class);
        purchaseController = mock(PurchaseController.class);
        excelFile = new File(tempFolder.getRoot(), "Daily_Financial_Summary.xlsx");

        ReflectionTestUtils.setField(service, "outputDir", tempFolder.getRoot().getAbsolutePath());
        ReflectionTestUtils.setField(service, "filename", "Daily_Financial_Summary.xlsx");
        ReflectionTestUtils.setField(service, "userRepository", userRepository);
        ReflectionTestUtils.setField(service, "purchaseController", purchaseController);
    }

    @Test
    public void schedulerCronConfiguredFor10PmIst() throws Exception {
        Method m = DailyFinancialSummaryExcelScheduler.class.getMethod("runNightlyExcelExport");
        Scheduled scheduled = m.getAnnotation(Scheduled.class);
        assertNotNull("Expected @Scheduled annotation on runNightlyExcelExport", scheduled);
        assertEquals("0 0 22 * * *", scheduled.cron());
        assertEquals("Asia/Kolkata", scheduled.zone());
    }

    @Test
    public void incrementalUpdatePreservesHistoryAndPreventsDuplicates() throws Exception {
        // Day 1: 2026-12-21
        AggregatedDataDTO d21 = dto("2026-12-21", 500.0, 50000.0, 700.0, 68000.0, 1200.0, "SAFAI EXP", 300.0);
        service.upsertRowsIntoFile(excelFile, DailyFinancialSummaryExcelService.SHEET_NAME, "2026-12-21", Collections.singletonList(d21));
        assertTrue(excelFile.exists());

        // Day 2: 2026-12-22
        AggregatedDataDTO d22 = dto("2026-12-22", 600.0, 61000.0, 800.0, 78000.0, 900.0, "TRAVELING EXP", 500.0);
        service.upsertRowsIntoFile(excelFile, DailyFinancialSummaryExcelService.SHEET_NAME, "2026-12-22", Collections.singletonList(d22));

        // Re-run Day 2: 2026-12-22 with updated sales (should update in place, NOT duplicate!)
        AggregatedDataDTO d22Updated = dto("2026-12-22", 650.0, 66000.0, 800.0, 78000.0, 900.0, "TRAVELING EXP", 500.0);
        service.upsertRowsIntoFile(excelFile, DailyFinancialSummaryExcelService.SHEET_NAME, "2026-12-22", Collections.singletonList(d22Updated));

        // Day 3: 2026-12-23
        AggregatedDataDTO d23 = dto("2026-12-23", 400.0, 40500.0, 500.0, 49000.0, 400.0, "SAFAI EXP", 200.0);
        service.upsertRowsIntoFile(excelFile, DailyFinancialSummaryExcelService.SHEET_NAME, "2026-12-23", Collections.singletonList(d23));

        // Re-open Excel and verify structure, rows, no duplicates, and SUM formulas
        try (FileInputStream fis = new FileInputStream(excelFile);
             Workbook wb = new XSSFWorkbook(fis)) {
            Sheet sheet = wb.getSheet(DailyFinancialSummaryExcelService.SHEET_NAME);
            assertNotNull(sheet);

            // Header (row 0) + 3 date rows (1,2,3) + Total row (4) => lastRowNum == 4
            assertEquals("Expected header + 3 unique dates + Total row", 4, sheet.getLastRowNum());
            assertEquals("Date", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("2026-12-21", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("2026-12-22", sheet.getRow(2).getCell(0).getStringCellValue());
            assertEquals("2026-12-23", sheet.getRow(3).getCell(0).getStringCellValue());
            assertEquals("Total", sheet.getRow(4).getCell(0).getStringCellValue());

            int petrolLtrCol = findCol(sheet.getRow(0), "Petrol Sale LTR");
            int petrolRsCol = findCol(sheet.getRow(0), "Petrol Sale Rs");
            int totalValueCol = findCol(sheet.getRow(0), "Total Value");
            assertTrue(petrolLtrCol > 0 && petrolRsCol > 0 && totalValueCol > 0);

            // Day 1 unchanged
            assertEquals(500.0, sheet.getRow(1).getCell(petrolLtrCol).getNumericCellValue(), 0.01);
            assertEquals(50000.0, sheet.getRow(1).getCell(petrolRsCol).getNumericCellValue(), 0.01);
            // Day 2 updated in place (650 L, ₹66,000)
            assertEquals(650.0, sheet.getRow(2).getCell(petrolLtrCol).getNumericCellValue(), 0.01);
            assertEquals(66000.0, sheet.getRow(2).getCell(petrolRsCol).getNumericCellValue(), 0.01);
            // Day 3 appended
            assertEquals(400.0, sheet.getRow(3).getCell(petrolLtrCol).getNumericCellValue(), 0.01);

            // Total row uses live SUM formula covering rows 2..4
            Cell totalCell = sheet.getRow(4).getCell(petrolLtrCol);
            assertEquals(CellType.FORMULA, totalCell.getCellType());
            assertEquals("SUM(D2:D4)", totalCell.getCellFormula());

            // Dynamic expense headers preserved across all updates
            assertTrue(findCol(sheet.getRow(0), "SAFAI EXP") > 0);
            assertTrue(findCol(sheet.getRow(0), "TRAVELING EXP") > 0);
        }
    }

    @Test
    public void recoverMissedDatesBackfillsChronologically() throws Exception {
        DAOUser mgr = new DAOUser();
        mgr.setId(2L);
        mgr.setUsername("narayansinh");
        mgr.setRole("PUMP_MANAGER");
        mgr.setActive(true);
        mgr.setDatabaseName("pump_test_db");
        mgr.setFirstName("Shree Harsiddhi KSK");

        when(userRepository.findAll()).thenReturn(Collections.singletonList(mgr));
        when(purchaseController.getAggregatedData(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(inv -> Collections.singletonList(
                        dto(inv.getArgument(0), 100.0, 10000.0, 200.0, 19000.0, 0.0, "SAFAI EXP", 50.0)
                ));

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate threeDaysAgo = today.minusDays(3);
        File stateFile = new File(tempFolder.getRoot(), ".daily_summary_last_date");
        Files.write(stateFile.toPath(), threeDaysAgo.format(DateTimeFormatter.ISO_LOCAL_DATE).getBytes(StandardCharsets.UTF_8));

        int recovered = service.recoverMissedDates();
        assertTrue("Expected at least 2 missed dates recovered", recovered >= 2);
        assertTrue(excelFile.exists());

        try (FileInputStream fis = new FileInputStream(excelFile);
             Workbook wb = new XSSFWorkbook(fis)) {
            Sheet sheet = wb.getSheet(DailyFinancialSummaryExcelService.SHEET_NAME);
            assertNotNull(sheet);
            // At least header + 2 recovered dates + Total
            assertTrue(sheet.getLastRowNum() >= 3);
        }
    }

    private AggregatedDataDTO dto(String date, double pLtr, double pRs, double dLtr, double dRs, double kharch, String expName, double expPrice) {
        AggregatedDataDTO d = new AggregatedDataDTO();
        d.setDate(date);
        d.setPetrolTotalOpenMeter(1000.0);
        d.setPetrolTotalCloseMeter(1000.0 + pLtr);
        d.setPetrolTotalSum(pLtr);
        d.setPetrolRate(pRs / pLtr);
        d.setPetrolTotalTotalSell(pRs);
        d.setDieselTotalOpenMeter(2000.0);
        d.setDieselTotalCloseMeter(2000.0 + dLtr);
        d.setDieselTotalSum(dLtr);
        d.setDieselRate(dRs / dLtr);
        d.setDieselTotalTotalSell(dRs);
        d.setKharchTotal(kharch);
        Map<String, Object> exp = new HashMap<>();
        exp.put("expenses", expName);
        exp.put("total_price", expPrice);
        d.setExpensesList(Collections.singletonList(exp));
        return d;
    }

    private int findCol(Row headerRow, String name) {
        for (int c = 0; c < headerRow.getLastCellNum(); c++) {
            Cell cell = headerRow.getCell(c);
            if (cell != null && name.equals(cell.getStringCellValue())) return c;
        }
        return -1;
    }
}
