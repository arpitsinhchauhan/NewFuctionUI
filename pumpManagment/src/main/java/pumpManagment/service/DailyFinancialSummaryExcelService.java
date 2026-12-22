package pumpManagment.service;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import pumpManagment.Entity.AggregatedDataDTO;
import pumpManagment.context.TenantContext;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.UserRepository;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Generates and incrementally updates the single Daily_Financial_Summary.xlsx file
 * matching the exact columns and calculations of:
 * Pump Financial & Operational Audit -> Financial Excel Export Reports -> Module No. 3: Daily Financial Summary.
 */
@Service
public class DailyFinancialSummaryExcelService {

    private static final Logger log = LoggerFactory.getLogger(DailyFinancialSummaryExcelService.class);

    public static final String SHEET_NAME = "Daily Financial Summary";
    public static final String DEFAULT_DIR = "C:\\Program Files\\pumpdetails-eni";
    public static final String DEFAULT_FILENAME = "Daily_Financial_Summary.xlsx";
    private static final String STATE_FILENAME = ".daily_summary_last_date";
    private static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final int MAX_RECOVERY_DAYS = 30;
    private static final int MAX_WRITE_RETRIES = 3;

    // Exact base column order matching pump-detail.component.ts (Module No. 3: Daily Financial Summary)
    private static final String[] BASE_HEADER_KEYS = {
            "date",
            "petrolTotalOpenMeter", "petrolTotalCloseMeter", "petrolTotalSum", "petrolRate", "petrolTotalTotalSell", "petrolgatt_Total",
            "dieselTotalOpenMeter", "dieselTotalCloseMeter", "dieselTotalSum", "dieselRate", "dieselTotalTotalSell", "dieselgatt_Total",
            "oilTotalPrice", "kharchTotal",
            "petrolSkuNumber", "petrolQuantity", "petrolTotal", "petrolVat", "petrolCess", "petrolJtcpercentage", "petrolTotalPurchase",
            "dieselSkuNumber", "dieselQuantity", "dieselTotal", "dieselVat", "dieselCess", "dieselJtcpercentage", "dieselTotalPurchase",
            "oilQuantity", "oilType", "oilGstPercentage",
            "oilHsn", "oilMrp", "oilNetAmount", "oilNetTotal", "oilQtyLtrOrKg", "oilRate",
            "oilSkuName", "oilSkuNumber", "oilTaxableValue", "oilUnit", "oilVendorName",
            "oilCessAmount", "oilCessPercentage", "oilDiscount", "oilGstAmount",
            "amountTotal", "jamaTotal", "bakiTotal", "locl_balance_Total",
            "xppetrolOpenMeter", "xppetrolCloseMeter", "xppetrolTotalSum", "xppetrolRate", "xppetrolTotalSell", "xppetrolgatt_Total",
            "xppetrolSkuNumber", "xppetrolQuantity", "xppetrolTotal", "xppetrolVat", "xppetrolCess", "xppetrolJtcpercentage", "xppetrolTotalPurchase",
            "powerdieselOpenMeter", "powerdieselCloseMeter", "powerdieselTotalSum", "powerdieselRate", "powerdieselTotalSell", "power_dieselgatt_Total",
            "powerdieselSkuNumber", "powerdieselQuantity", "powerdieselTotal", "powerdieselVat", "powerdieselCess", "powerdieselJtcpercentage", "powerdieselTotalPurchase",
            "totalValue"
    };

    private static final Map<String, String> HEADER_DISPLAY_MAP = buildHeaderDisplayMap();
    private static final Set<String> NON_SUM_KEYS = new HashSet<>(Arrays.asList(
            "date",
            "petrolTotalOpenMeter", "petrolTotalCloseMeter", "petrolRate",
            "dieselTotalOpenMeter", "dieselTotalCloseMeter", "dieselRate",
            "petrolSkuNumber", "dieselSkuNumber",
            "oilType", "oilHsn", "oilSkuName", "oilSkuNumber", "oilUnit", "oilVendorName",
            "xppetrolOpenMeter", "xppetrolCloseMeter", "xppetrolRate", "xppetrolSkuNumber",
            "powerdieselOpenMeter", "powerdieselCloseMeter", "powerdieselRate", "powerdieselSkuNumber"
    ));

    private static final Set<String> TEXT_KEYS = new HashSet<>(Arrays.asList(
            "date", "petrolSkuNumber", "dieselSkuNumber",
            "oilType", "oilHsn", "oilSkuName", "oilSkuNumber", "oilUnit", "oilVendorName",
            "xppetrolSkuNumber", "powerdieselSkuNumber"
    ));

    private final ReentrantLock fileLock = new ReentrantLock();

    @Value("${report.excel.outputDir:" + DEFAULT_DIR + "}")
    private String outputDir;

    @Value("${report.excel.filename:" + DEFAULT_FILENAME + "}")
    private String filename;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PurchaseController purchaseController;

    private static Map<String, String> buildHeaderDisplayMap() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("date", "Date");
        m.put("petrolTotalOpenMeter", "Petrol Open Meter");
        m.put("petrolTotalCloseMeter", "Petrol Close Meter");
        m.put("petrolTotalSum", "Petrol Sale LTR");
        m.put("petrolRate", "Petrol Sale Rate");
        m.put("petrolTotalTotalSell", "Petrol Sale Rs");
        m.put("petrolgatt_Total", "Petrol Gatt LTR");
        m.put("dieselTotalOpenMeter", "Diesel Open Meter");
        m.put("dieselTotalCloseMeter", "Diesel Close Meter");
        m.put("dieselTotalSum", "Diesel Sale LTR");
        m.put("dieselRate", "Diesel Sale Rate");
        m.put("dieselTotalTotalSell", "Diesel Sale Rs");
        m.put("dieselgatt_Total", "Diesel Gatt LTR");
        m.put("oilTotalPrice", "Oil Sale Total Rs");
        m.put("kharchTotal", "Indirect Expenses Rs");
        m.put("petrolSkuNumber", "Petrol Purchase SKU Number");
        m.put("petrolQuantity", "Petrol Purchase Ltr");
        m.put("petrolTotal", "Petrol Purchase Rs");
        m.put("petrolVat", "Petrol Purchase Vat");
        m.put("petrolCess", "Petrol Purchase Cess");
        m.put("petrolJtcpercentage", "Petrol Purchase JTC");
        m.put("petrolTotalPurchase", "Petrol Purchase Total Rs");
        m.put("dieselSkuNumber", "Diesel Purchase SKU Number");
        m.put("dieselQuantity", "Diesel Purchase Ltr");
        m.put("dieselTotal", "Diesel Purchase Rs");
        m.put("dieselVat", "Diesel Purchase Vat");
        m.put("dieselCess", "Diesel Purchase Cess");
        m.put("dieselJtcpercentage", "Diesel Purchase JTC");
        m.put("dieselTotalPurchase", "Diesel Purchase Total Rs");
        m.put("oilQuantity", "Oil Quantity");
        m.put("oilType", "Oil Type");
        m.put("oilGstPercentage", "Oil GST %");
        m.put("oilHsn", "Oil HSN");
        m.put("oilMrp", "Oil MRP");
        m.put("oilNetAmount", "Oil Net Amount");
        m.put("oilNetTotal", "Oil Net Total");
        m.put("oilQtyLtrOrKg", "Oil Qty Ltr/Kg");
        m.put("oilRate", "Oil Rate");
        m.put("oilSkuName", "Oil SKU Name");
        m.put("oilSkuNumber", "Oil SKU Number");
        m.put("oilTaxableValue", "Oil Taxable Value");
        m.put("oilUnit", "Oil Unit");
        m.put("oilVendorName", "Oil Vendor Name");
        m.put("oilCessAmount", "Oil Cess Amount");
        m.put("oilCessPercentage", "Oil Cess %");
        m.put("oilDiscount", "Oil Discount");
        m.put("oilGstAmount", "Oil GST Amount");
        m.put("amountTotal", "ATM Daily Rs");
        m.put("jamaTotal", "Customer Credit Bill");
        m.put("bakiTotal", "Customer Outstanding Bill");
        m.put("locl_balance_Total", "Credit Total");
        m.put("xppetrolOpenMeter", "XP Petrol Open Meter");
        m.put("xppetrolCloseMeter", "XP Petrol Close Meter");
        m.put("xppetrolTotalSum", "XP Petrol Sale LTR");
        m.put("xppetrolRate", "XP Petrol Sale Rate");
        m.put("xppetrolTotalSell", "XP Petrol Sale Rs");
        m.put("xppetrolgatt_Total", "XP Petrol Gatt LTR");
        m.put("xppetrolSkuNumber", "XP Petrol Purchase SKU Number");
        m.put("xppetrolQuantity", "XP Petrol Purchase Ltr");
        m.put("xppetrolTotal", "XP Petrol Purchase Rs");
        m.put("xppetrolVat", "XP Petrol Purchase Vat");
        m.put("xppetrolCess", "XP Petrol Purchase Cess");
        m.put("xppetrolJtcpercentage", "XP Petrol Purchase JTC");
        m.put("xppetrolTotalPurchase", "XP Petrol Purchase Total Rs");
        m.put("powerdieselOpenMeter", "Power Diesel Open Meter");
        m.put("powerdieselCloseMeter", "Power Diesel Close Meter");
        m.put("powerdieselTotalSum", "Power Diesel Sale LTR");
        m.put("powerdieselRate", "Power Diesel Sale Rate");
        m.put("powerdieselTotalSell", "Power Diesel Sale Rs");
        m.put("power_dieselgatt_Total", "Power Diesel Gatt LTR");
        m.put("powerdieselSkuNumber", "Power Diesel Purchase SKU Number");
        m.put("powerdieselQuantity", "Power Diesel Purchase Ltr");
        m.put("powerdieselTotal", "Power Diesel Purchase Rs");
        m.put("powerdieselVat", "Power Diesel Purchase Vat");
        m.put("powerdieselCess", "Power Diesel Purchase Cess");
        m.put("powerdieselJtcpercentage", "Power Diesel Purchase JTC");
        m.put("powerdieselTotalPurchase", "Power Diesel Purchase Total Rs");
        m.put("totalValue", "Total Value");
        return m;
    }

    /**
     * Updates Daily_Financial_Summary.xlsx for a specific date (yyyy-MM-dd)
     * across all active PUMP_MANAGER accounts using existing aggregated report logic.
     */
    public boolean generateOrUpdateForDate(String targetDate) {
        if (!fileLock.tryLock()) {
            log.warn("DailyFinancialSummaryExcelService: another execution is already updating the Excel file; skipping date {}", targetDate);
            return false;
        }
        try {
            List<DAOUser> managers = findActivePumpManagers();
            if (managers.isEmpty()) {
                log.info("DailyFinancialSummaryExcelService: no active PUMP_MANAGER found for date {}", targetDate);
                return false;
            }

            ensureDirectoryExists();
            File excelFile = getExcelFile();

            Map<String, Map<String, Map<String, Object>>> allSheetsData = new LinkedHashMap<>();
            Map<String, List<String>> allSheetHeaders = new LinkedHashMap<>();

            // Load existing workbook sheets if file exists
            if (excelFile.exists() && excelFile.length() > 0) {
                loadExistingWorkbook(excelFile, allSheetsData, allSheetHeaders);
            }

            int updatedSheets = 0;
            for (int i = 0; i < managers.size(); i++) {
                DAOUser manager = managers.get(i);
                String sheetName = (i == 0)
                        ? SHEET_NAME
                        : sanitizeSheetName(SHEET_NAME + " - " + resolvePumpLabel(manager));

                String dbName = manager.getDatabaseName() != null ? manager.getDatabaseName().trim().toLowerCase() : "";
                if (dbName.isEmpty() || TenantContext.MASTER_DB.equalsIgnoreCase(dbName)) {
                    log.debug("Skipping manager id={} (no tenant DB)", manager.getId());
                    continue;
                }

                try {
                    TenantContext.setCurrentTenant(dbName);
                    List<AggregatedDataDTO> raw = purchaseController.getAggregatedData(
                            targetDate, targetDate,
                            String.valueOf(manager.getId()),
                            String.valueOf(manager.getId())
                    );
                    Map<String, Object> rowData = mergeAggregatedToRow(targetDate, raw);

                    Map<String, Map<String, Object>> dateRows = allSheetsData.computeIfAbsent(sheetName, k -> new TreeMap<>());
                    List<String> headers = allSheetHeaders.computeIfAbsent(sheetName, k -> new ArrayList<>(Arrays.asList(BASE_HEADER_KEYS)));

                    // Ensure any newly encountered dynamic expense headers are added cleanly
                    for (String key : rowData.keySet()) {
                        if (!headers.contains(key)) {
                            headers.add(key);
                        }
                    }

                    // Upsert by date (updates existing date in place, appends new date chronologically)
                    dateRows.put(targetDate, rowData);
                    updatedSheets++;
                    log.info("Prepared Daily Financial Summary row for sheet='{}', date={}, manager={}, totalValue={}",
                            sheetName, targetDate, manager.getUsername(), rowData.get("totalValue"));
                } catch (Exception ex) {
                    log.error("Failed to fetch Daily Financial Summary for manager={} db={} date={}: {}",
                            manager.getUsername(), dbName, targetDate, ex.getMessage(), ex);
                } finally {
                    TenantContext.clear();
                }
            }

            if (updatedSheets == 0) {
                log.warn("No sheets updated for date {}; leaving existing Excel file untouched.", targetDate);
                return false;
            }

            writeWorkbookAtomically(excelFile, allSheetsData, allSheetHeaders);
            saveLastProcessedDate(targetDate);
            log.info("Successfully updated '{}' for date {}", excelFile.getAbsolutePath(), targetDate);
            return true;
        } catch (Exception e) {
            log.error("Error updating Daily_Financial_Summary.xlsx for date {}: {}", targetDate, e.getMessage(), e);
            return false;
        } finally {
            fileLock.unlock();
        }
    }

    /**
     * Checks whether any scheduled 10:00 PM runs were missed while the app/PC was off
     * and safely catches up in chronological order without creating duplicates.
     */
    public int recoverMissedDates() {
        LocalDate today = LocalDate.now(IST_ZONE);
        LocalDate lastScheduledExpected = LocalTime.now(IST_ZONE).isBefore(LocalTime.of(22, 0))
                ? today.minusDays(1)
                : today;

        LocalDate lastRecorded = readLastProcessedDate();
        if (lastRecorded == null) {
            // First run on fresh setup: only backfill today if past 22:00, otherwise wait for 22:00
            if (LocalTime.now(IST_ZONE).isBefore(LocalTime.of(22, 0))) {
                log.info("DailyFinancialSummaryExcelService: fresh setup before 22:00 IST; waiting for scheduled 10:00 PM run.");
                return 0;
            }
            return generateOrUpdateForDate(today.format(ISO_DATE)) ? 1 : 0;
        }

        if (!lastRecorded.isBefore(lastScheduledExpected)) {
            log.info("DailyFinancialSummaryExcelService: no missed dates (lastRecorded={}, expected={}).", lastRecorded, lastScheduledExpected);
            return 0;
        }

        LocalDate start = lastRecorded.plusDays(1);
        LocalDate earliestAllowed = lastScheduledExpected.minusDays(MAX_RECOVERY_DAYS - 1);
        if (start.isBefore(earliestAllowed)) {
            start = earliestAllowed;
        }

        int recovered = 0;
        for (LocalDate d = start; !d.isAfter(lastScheduledExpected); d = d.plusDays(1)) {
            String iso = d.format(ISO_DATE);
            log.info("Recovering missed Daily Financial Summary for date {}", iso);
            if (generateOrUpdateForDate(iso)) {
                recovered++;
            }
        }
        return recovered;
    }

    /**
     * Public helper for testing upsert logic cleanly with a caller-supplied Excel file and DTO rows.
     */
    public void upsertRowsIntoFile(File excelFile, String sheetName, String targetDate, List<AggregatedDataDTO> raw) throws IOException {
        fileLock.lock();
        try {
            File parent = excelFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            Map<String, Map<String, Map<String, Object>>> allSheetsData = new LinkedHashMap<>();
            Map<String, List<String>> allSheetHeaders = new LinkedHashMap<>();
            if (excelFile.exists() && excelFile.length() > 0) {
                loadExistingWorkbook(excelFile, allSheetsData, allSheetHeaders);
            }
            Map<String, Object> rowData = mergeAggregatedToRow(targetDate, raw);
            Map<String, Map<String, Object>> dateRows = allSheetsData.computeIfAbsent(sheetName, k -> new TreeMap<>());
            List<String> headers = allSheetHeaders.computeIfAbsent(sheetName, k -> new ArrayList<>(Arrays.asList(BASE_HEADER_KEYS)));
            for (String key : rowData.keySet()) {
                if (!headers.contains(key)) {
                    headers.add(key);
                }
            }
            dateRows.put(targetDate, rowData);
            writeWorkbookAtomically(excelFile, allSheetsData, allSheetHeaders);
        } finally {
            fileLock.unlock();
        }
    }

    /**
     * Merges all AggregatedDataDTO records for a single date identically to pump-detail.component.ts mergeAggregatedByDate().
     */
    Map<String, Object> mergeAggregatedToRow(String date, List<AggregatedDataDTO> list) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (String key : BASE_HEADER_KEYS) {
            row.put(key, TEXT_KEYS.contains(key) ? "" : 0.0);
        }
        row.put("date", date);

        if (list == null || list.isEmpty()) {
            return row;
        }

        for (AggregatedDataDTO item : list) {
            if (item == null) continue;
            // Opening meter = min non-zero, closing meter = max
            mergeMinNonZero(row, "petrolTotalOpenMeter", item.getPetrolTotalOpenMeter());
            mergeMax(row, "petrolTotalCloseMeter", item.getPetrolTotalCloseMeter());
            add(row, "petrolTotalSum", item.getPetrolTotalSum());
            if (nz(item.getPetrolRate()) > 0) row.put("petrolRate", nz(item.getPetrolRate()));
            add(row, "petrolTotalTotalSell", item.getPetrolTotalTotalSell());
            add(row, "petrolgatt_Total", item.getPetrolgatt_Total());

            mergeMinNonZero(row, "dieselTotalOpenMeter", item.getDieselTotalOpenMeter());
            mergeMax(row, "dieselTotalCloseMeter", item.getDieselTotalCloseMeter());
            add(row, "dieselTotalSum", item.getDieselTotalSum());
            if (nz(item.getDieselRate()) > 0) row.put("dieselRate", nz(item.getDieselRate()));
            add(row, "dieselTotalTotalSell", item.getDieselTotalTotalSell());
            add(row, "dieselgatt_Total", item.getDieselgatt_Total());

            add(row, "oilTotalPrice", item.getOilTotalPrice());
            add(row, "kharchTotal", item.getKharchTotal());

            keepFirstNonEmpty(row, "petrolSkuNumber", item.getPetrolSkuNumber());
            add(row, "petrolQuantity", item.getPetrolQuantity());
            add(row, "petrolTotal", item.getPetrolTotal());
            add(row, "petrolVat", item.getPetrolVat());
            add(row, "petrolCess", item.getPetrolCess());
            add(row, "petrolJtcpercentage", item.getPetrolJtcpercentage());
            add(row, "petrolTotalPurchase", item.getPetrolTotalPurchase());

            keepFirstNonEmpty(row, "dieselSkuNumber", item.getDieselSkuNumber());
            add(row, "dieselQuantity", item.getDieselQuantity());
            add(row, "dieselTotal", item.getDieselTotal());
            add(row, "dieselVat", item.getDieselVat());
            add(row, "dieselCess", item.getDieselCess());
            add(row, "dieselJtcpercentage", item.getDieselJtcpercentage());
            add(row, "dieselTotalPurchase", item.getDieselTotalPurchase());

            add(row, "oilQuantity", item.getOilQuantity());
            keepFirstNonEmpty(row, "oilType", item.getOilType());
            if (nz(item.getOilGstPercentage()) > 0) row.put("oilGstPercentage", nz(item.getOilGstPercentage()));
            keepFirstNonEmpty(row, "oilHsn", item.getOilHsn());
            if (nz(item.getOilMrp()) > 0) row.put("oilMrp", nz(item.getOilMrp()));
            add(row, "oilNetAmount", item.getOilNetAmount());
            add(row, "oilNetTotal", item.getOilNetTotal());
            add(row, "oilQtyLtrOrKg", item.getOilQtyLtrOrKg());
            if (nz(item.getOilRate()) > 0) row.put("oilRate", nz(item.getOilRate()));
            keepFirstNonEmpty(row, "oilSkuName", item.getOilSkuName());
            keepFirstNonEmpty(row, "oilSkuNumber", item.getOilSkuNumber());
            add(row, "oilTaxableValue", item.getOilTaxableValue());
            keepFirstNonEmpty(row, "oilUnit", item.getOilUnit());
            keepFirstNonEmpty(row, "oilVendorName", item.getOilVendorName());
            add(row, "oilCessAmount", item.getOilCessAmount());
            if (nz(item.getOilCessPercentage()) > 0) row.put("oilCessPercentage", nz(item.getOilCessPercentage()));
            add(row, "oilDiscount", item.getOilDiscount());
            add(row, "oilGstAmount", item.getOilGstAmount());

            add(row, "amountTotal", item.getAmountTotal());
            add(row, "jamaTotal", item.getJamaTotal());
            add(row, "bakiTotal", item.getBakiTotal());
            add(row, "locl_balance_Total", item.getLocl_balance_Total());

            mergeMinNonZero(row, "xppetrolOpenMeter", item.getXppetrolOpenMeter());
            mergeMax(row, "xppetrolCloseMeter", item.getXppetrolCloseMeter());
            add(row, "xppetrolTotalSum", item.getXppetrolTotalSum());
            if (nz(item.getXppetrolRate()) > 0) row.put("xppetrolRate", nz(item.getXppetrolRate()));
            add(row, "xppetrolTotalSell", item.getXppetrolTotalSell());
            add(row, "xppetrolgatt_Total", item.getXppetrolgatt_Total());
            keepFirstNonEmpty(row, "xppetrolSkuNumber", item.getXppetrolSkuNumber());
            add(row, "xppetrolQuantity", item.getXppetrolQuantity());
            add(row, "xppetrolTotal", item.getXppetrolTotal());
            add(row, "xppetrolVat", item.getXppetrolVat());
            add(row, "xppetrolCess", item.getXppetrolCess());
            add(row, "xppetrolJtcpercentage", item.getXppetrolJtcpercentage());
            add(row, "xppetrolTotalPurchase", item.getXppetrolTotalPurchase());

            mergeMinNonZero(row, "powerdieselOpenMeter", item.getPowerdieselOpenMeter());
            mergeMax(row, "powerdieselCloseMeter", item.getPowerdieselCloseMeter());
            add(row, "powerdieselTotalSum", item.getPowerdieselTotalSum());
            if (nz(item.getPowerdieselRate()) > 0) row.put("powerdieselRate", nz(item.getPowerdieselRate()));
            add(row, "powerdieselTotalSell", item.getPowerdieselTotalSell());
            add(row, "power_dieselgatt_Total", item.getPower_dieselgatt_Total());
            keepFirstNonEmpty(row, "powerdieselSkuNumber", item.getPowerdieselSkuNumber());
            add(row, "powerdieselQuantity", item.getPowerdieselQuantity());
            add(row, "powerdieselTotal", item.getPowerdieselTotal());
            add(row, "powerdieselVat", item.getPowerdieselVat());
            add(row, "powerdieselCess", item.getPowerdieselCess());
            add(row, "powerdieselJtcpercentage", item.getPowerdieselJtcpercentage());
            add(row, "powerdieselTotalPurchase", item.getPowerdieselTotalPurchase());

            if (item.getExpensesList() != null) {
                for (Map<String, Object> exp : item.getExpensesList()) {
                    if (exp == null || exp.get("expenses") == null) continue;
                    String expName = String.valueOf(exp.get("expenses")).trim();
                    if (expName.isEmpty()) continue;
                    double price = objToDouble(exp.get("total_price"));
                    add(row, expName, price);
                }
            }
        }

        // Exact same totalValue formula as pump-detail.component.ts processAggregatedData()
        double totalVal = objToDouble(row.get("petrolTotalTotalSell"))
                + objToDouble(row.get("dieselTotalTotalSell"))
                + objToDouble(row.get("xppetrolTotalSell"))
                + objToDouble(row.get("powerdieselTotalSell"))
                + objToDouble(row.get("oilTotalPrice"));
        row.put("totalValue", totalVal);

        return row;
    }

    private void loadExistingWorkbook(
            File file,
            Map<String, Map<String, Map<String, Object>>> allSheetsData,
            Map<String, List<String>> allSheetHeaders) {
        Map<String, String> displayToKey = new HashMap<>();
        for (Map.Entry<String, String> e : HEADER_DISPLAY_MAP.entrySet()) {
            displayToKey.put(e.getValue().trim().toLowerCase(), e.getKey());
        }

        try (FileInputStream fis = new FileInputStream(file);
             Workbook wb = new XSSFWorkbook(fis)) {
            DataFormatter formatter = new DataFormatter();
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                String name = sheet.getSheetName();
                Row headerRow = sheet.getRow(0);
                if (headerRow == null) continue;

                List<String> keys = new ArrayList<>();
                for (int c = 0; c < headerRow.getLastCellNum(); c++) {
                    String display = formatter.formatCellValue(headerRow.getCell(c)).trim();
                    if (display.isEmpty()) continue;
                    String key = displayToKey.getOrDefault(display.toLowerCase(), display);
                    keys.add(key);
                }
                // Ensure all base headers exist even if file was edited manually
                for (String bk : BASE_HEADER_KEYS) {
                    if (!keys.contains(bk)) keys.add(bk);
                }
                allSheetHeaders.put(name, keys);

                Map<String, Map<String, Object>> dateRows = new TreeMap<>();
                for (int r = 1; r <= sheet.getLastRowNum(); r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) continue;
                    String dateVal = formatter.formatCellValue(row.getCell(0)).trim();
                    if (dateVal.isEmpty() || "Total".equalsIgnoreCase(dateVal)) continue;

                    Map<String, Object> record = new LinkedHashMap<>();
                    for (int c = 0; c < keys.size() && c < headerRow.getLastCellNum(); c++) {
                        String key = keys.get(c);
                        Cell cell = row.getCell(c);
                        if (cell == null) {
                            record.put(key, TEXT_KEYS.contains(key) ? "" : 0.0);
                        } else if (TEXT_KEYS.contains(key)) {
                            record.put(key, formatter.formatCellValue(cell).trim());
                        } else if (cell.getCellType() == CellType.NUMERIC || cell.getCellType() == CellType.FORMULA) {
                            try {
                                record.put(key, cell.getNumericCellValue());
                            } catch (Exception ex) {
                                record.put(key, objToDouble(formatter.formatCellValue(cell)));
                            }
                        } else {
                            record.put(key, objToDouble(formatter.formatCellValue(cell)));
                        }
                    }
                    dateRows.put(dateVal, record);
                }
                allSheetsData.put(name, dateRows);
            }
        } catch (Exception e) {
            log.error("Could not read existing Excel file {}; aborting overwrite to protect prior data: {}", file.getAbsolutePath(), e.getMessage());
            throw new IllegalStateException("Failed to read existing Excel file: " + e.getMessage(), e);
        }
    }

    private void writeWorkbookAtomically(
            File targetFile,
            Map<String, Map<String, Map<String, Object>>> allSheetsData,
            Map<String, List<String>> allSheetHeaders) throws IOException {

        File tempFile = new File(targetFile.getParentFile(), targetFile.getName() + ".tmp");

        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            // Styles
            XSSFCellStyle headerStyle = wb.createCellStyle();
            headerStyle.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 11, (byte) 37, (byte) 69}, null));
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            XSSFFont headerFont = wb.createFont();
            headerFont.setBold(true);
            headerFont.setColor(IndexedColors.WHITE.getIndex());
            headerFont.setFontHeightInPoints((short) 10);
            headerStyle.setFont(headerFont);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
            applyThinBorders(headerStyle);

            DataFormat fmt = wb.createDataFormat();
            short numFmt = fmt.getFormat("#,##0.00");

            XSSFCellStyle dataNumStyle = wb.createCellStyle();
            dataNumStyle.setDataFormat(numFmt);
            applyThinBorders(dataNumStyle);

            XSSFCellStyle dataTextStyle = wb.createCellStyle();
            applyThinBorders(dataTextStyle);

            XSSFCellStyle altNumStyle = wb.createCellStyle();
            altNumStyle.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 244, (byte) 248, (byte) 252}, null));
            altNumStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            altNumStyle.setDataFormat(numFmt);
            applyThinBorders(altNumStyle);

            XSSFCellStyle altTextStyle = wb.createCellStyle();
            altTextStyle.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 244, (byte) 248, (byte) 252}, null));
            altTextStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            applyThinBorders(altTextStyle);

            XSSFCellStyle totalLabelStyle = wb.createCellStyle();
            totalLabelStyle.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 219, (byte) 234, (byte) 254}, null));
            totalLabelStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            XSSFFont totalFont = wb.createFont();
            totalFont.setBold(true);
            totalFont.setColor(new XSSFColor(new byte[]{(byte) 11, (byte) 37, (byte) 69}, null));
            totalLabelStyle.setFont(totalFont);
            applyThinBorders(totalLabelStyle);

            XSSFCellStyle totalNumStyle = wb.createCellStyle();
            totalNumStyle.cloneStyleFrom(totalLabelStyle);
            totalNumStyle.setDataFormat(numFmt);

            for (Map.Entry<String, Map<String, Map<String, Object>>> entry : allSheetsData.entrySet()) {
                String sheetName = entry.getKey();
                Map<String, Map<String, Object>> dateRows = entry.getValue();
                List<String> keys = allSheetHeaders.getOrDefault(sheetName, Arrays.asList(BASE_HEADER_KEYS));

                XSSFSheet sheet = wb.createSheet(sheetName);
                sheet.createFreezePane(1, 1);

                // Row 0: Display Headers
                Row hRow = sheet.createRow(0);
                hRow.setHeightInPoints(24);
                for (int c = 0; c < keys.size(); c++) {
                    String key = keys.get(c);
                    String label = HEADER_DISPLAY_MAP.getOrDefault(key, key);
                    Cell cell = hRow.createCell(c);
                    cell.setCellValue(label);
                    cell.setCellStyle(headerStyle);
                }

                // Data rows sorted chronologically by Date
                int rIdx = 1;
                for (Map<String, Object> record : dateRows.values()) {
                    Row row = sheet.createRow(rIdx);
                    boolean alt = (rIdx % 2 == 0);
                    for (int c = 0; c < keys.size(); c++) {
                        String key = keys.get(c);
                        Object val = record.get(key);
                        Cell cell = row.createCell(c);
                        if (TEXT_KEYS.contains(key)) {
                            cell.setCellValue(val != null ? String.valueOf(val) : "");
                            cell.setCellStyle(alt ? altTextStyle : dataTextStyle);
                        } else {
                            cell.setCellValue(objToDouble(val));
                            cell.setCellStyle(alt ? altNumStyle : dataNumStyle);
                        }
                    }
                    rIdx++;
                }

                // Total row with live Excel SUM() formulas
                int lastDataExcelRow = rIdx; // 1-based Excel row index of last data row
                Row tRow = sheet.createRow(rIdx);
                for (int c = 0; c < keys.size(); c++) {
                    String key = keys.get(c);
                    Cell cell = tRow.createCell(c);
                    if (c == 0) {
                        cell.setCellValue("Total");
                        cell.setCellStyle(totalLabelStyle);
                    } else if (NON_SUM_KEYS.contains(key)) {
                        cell.setCellValue("");
                        cell.setCellStyle(totalLabelStyle);
                    } else {
                        String colLetter = toExcelColumn(c);
                        if (lastDataExcelRow >= 2) {
                            cell.setCellFormula("SUM(" + colLetter + "2:" + colLetter + lastDataExcelRow + ")");
                        } else {
                            cell.setCellValue(0.0);
                        }
                        cell.setCellStyle(totalNumStyle);
                    }
                }

                // Set clean readable widths (fast, works headless without AWT font metrics)
                for (int c = 0; c < keys.size(); c++) {
                    String label = HEADER_DISPLAY_MAP.getOrDefault(keys.get(c), keys.get(c));
                    int widthChars = Math.max(14, Math.min(28, label.length() + 4));
                    sheet.setColumnWidth(c, widthChars * 256);
                }
            }

            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                wb.write(fos);
                fos.flush();
            }
        }

        // Atomic replace with retry if Excel has the file temporarily locked
        IOException lastError = null;
        for (int attempt = 1; attempt <= MAX_WRITE_RETRIES; attempt++) {
            try {
                try {
                    Files.move(tempFile.toPath(), targetFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException ex) {
                lastError = ex;
                log.warn("Excel file write attempt {}/{} failed (possibly open/locked in Excel): {}",
                        attempt, MAX_WRITE_RETRIES, ex.getMessage());
                try { Thread.sleep(1200); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        }
        throw new IOException("Could not update " + targetFile.getAbsolutePath() + " (is it open in Excel?)", lastError);
    }

    private void applyThinBorders(CellStyle style) {
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        style.setTopBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setLeftBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setRightBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
    }

    private List<DAOUser> findActivePumpManagers() {
        List<DAOUser> all = userRepository.findAll();
        List<DAOUser> managers = new ArrayList<>();
        if (all == null) return managers;
        for (DAOUser u : all) {
            if (u != null && u.isActive() && "PUMP_MANAGER".equalsIgnoreCase(u.getRole())) {
                managers.add(u);
            }
        }
        managers.sort(Comparator.comparing(DAOUser::getId, Comparator.nullsLast(Long::compareTo)));
        return managers;
    }

    private String resolvePumpLabel(DAOUser manager) {
        if (manager.getFirstName() != null && !manager.getFirstName().trim().isEmpty()) {
            return manager.getFirstName().trim();
        }
        return manager.getUsername() != null ? manager.getUsername() : String.valueOf(manager.getId());
    }

    private String sanitizeSheetName(String raw) {
        String clean = raw.replaceAll("[\\\\/?*\\[\\]:]", " ").trim();
        return clean.length() > 31 ? clean.substring(0, 31).trim() : clean;
    }

    private void ensureDirectoryExists() throws IOException {
        File dir = new File(outputDir);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Unable to create Excel output directory: " + outputDir);
        }
    }

    public File getExcelFile() {
        return new File(outputDir, filename);
    }

    private File getStateFile() {
        return new File(outputDir, STATE_FILENAME);
    }

    private LocalDate readLastProcessedDate() {
        File sf = getStateFile();
        if (!sf.exists()) return null;
        try {
            String txt = new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8).trim();
            return txt.isEmpty() ? null : LocalDate.parse(txt, ISO_DATE);
        } catch (Exception e) {
            return null;
        }
    }

    private void saveLastProcessedDate(String isoDate) {
        try {
            Files.write(getStateFile().toPath(), isoDate.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (Exception e) {
            log.warn("Could not save scheduler state file: {}", e.getMessage());
        }
    }

    private String toExcelColumn(int zeroBasedIndex) {
        StringBuilder sb = new StringBuilder();
        int n = zeroBasedIndex;
        while (n >= 0) {
            sb.insert(0, (char) ('A' + (n % 26)));
            n = (n / 26) - 1;
        }
        return sb.toString();
    }

    private double nz(Double d) { return d != null ? d : 0.0; }

    private void add(Map<String, Object> row, String key, Double val) {
        double prev = objToDouble(row.get(key));
        row.put(key, prev + nz(val));
    }

    private void mergeMinNonZero(Map<String, Object> row, String key, Double val) {
        double v = nz(val);
        if (v <= 0) return;
        double cur = objToDouble(row.get(key));
        row.put(key, cur > 0 ? Math.min(cur, v) : v);
    }

    private void mergeMax(Map<String, Object> row, String key, Double val) {
        double v = nz(val);
        double cur = objToDouble(row.get(key));
        row.put(key, Math.max(cur, v));
    }

    private void keepFirstNonEmpty(Map<String, Object> row, String key, String val) {
        if (val == null || val.trim().isEmpty()) return;
        Object cur = row.get(key);
        if (cur == null || String.valueOf(cur).trim().isEmpty()) {
            row.put(key, val.trim());
        }
    }

    private double objToDouble(Object o) {
        if (o == null) return 0.0;
        if (o instanceof Number) return ((Number) o).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).replace(",", "").trim());
        } catch (Exception e) {
            return 0.0;
        }
    }
}
