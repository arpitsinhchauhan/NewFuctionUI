package pumpManagment.sedular;

import com.mailjet.client.MailjetClient;
import com.mailjet.client.MailjetRequest;
import com.mailjet.client.MailjetResponse;
import com.mailjet.client.resource.Email;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.xhtmlrenderer.pdf.ITextRenderer;
import pumpManagment.Entity.*;
import pumpManagment.context.TenantContext;
import pumpManagment.controller.PurchaseController;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;

import java.io.ByteArrayOutputStream;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Single nightly scheduler that runs at 10:00 PM IST and emails each active PUMP_MANAGER:
 * - Today's 2-page Daily Sales & Inventory Report PDF if today's daily report is filled.
 * - A reminder notification if today's daily report is not filled (null/empty).
 */
@Service
public class DailyReportNightlyScheduler {

    private static final Logger log = LoggerFactory.getLogger(DailyReportNightlyScheduler.class);
    private static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");
    private static final TemplateEngine SHARED_TEMPLATE_ENGINE = createTemplateEngine();

    @Value("${mailjet.apikey:}")
    private String mailjetApiKey;

    @Value("${mailjet.secretKey:}")
    private String mailjetSecretKey;

    @Value("${mailjet.fromEmail:arpitsinhchauhan634@gmail.com}")
    private String fromEmail;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DailyReportRepository dailyReportRepository;

    @Autowired
    private PetrolSellRepository petrolSellRepository;

    @Autowired
    private DieselSellRepository dieselSellRepository;

    @Autowired
    private XpPetorlRepository xpPetorlRepository;

    @Autowired
    private powerDieselRepository powerDieselRepository;

    @Autowired
    private OilSellRepository oilSellRepository;

    @Autowired
    private kharchrepository kharchrepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private jamabakiRepository jamabakiRepository;

    @Autowired
    private loclcreditRepository loclcreditRepository;

    @Autowired
    private moneyDetailsRepository moneyDetailsRepository;

    @Autowired
    private dailytotalRepository dailytotalRepository;

    @Autowired(required = false)
    private PurchaseController purchaseController;

    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    private static TemplateEngine createTemplateEngine() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        resolver.setCacheable(true);

        TemplateEngine engine = new TemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine;
    }

    /**
     * Runs every night at 10:00 PM (22:00) IST.
     */
    @Scheduled(cron = "0 0 22 * * *", zone = "Asia/Kolkata")
    public void sendNightlyDailyReports() {
        String todayIso = LocalDate.now(IST_ZONE).format(DateTimeFormatter.ISO_LOCAL_DATE);
        processNightlyReportsForDate(todayIso);
    }

    /**
     * Processes all active PUMP_MANAGER users for the given date (yyyy-MM-dd).
     * Returns number of managers notified (filled PDF or missing-report reminder).
     */
    public int processNightlyReportsForDate(String reportDate) {
        List<DAOUser> allUsers = userRepository.findAll();
        if (allUsers == null || allUsers.isEmpty()) {
            log.info("DailyReportNightlyScheduler: no users found for date {}", reportDate);
            return 0;
        }

        int notifiedCount = 0;
        String displayDate = formatDisplayDate(reportDate);

        for (DAOUser user : allUsers) {
            if (user == null || !user.isActive() || !"PUMP_MANAGER".equalsIgnoreCase(user.getRole())) {
                continue;
            }
            String email = user.getEmail() != null ? user.getEmail().trim() : "";
            String dbName = user.getDatabaseName() != null ? user.getDatabaseName().trim().toLowerCase() : "";
            if (email.isEmpty() || dbName.isEmpty() || TenantContext.MASTER_DB.equalsIgnoreCase(dbName)) {
                log.debug("DailyReportNightlyScheduler: skipping manager id={} (missing email or tenant DB)", user.getId());
                continue;
            }

            List<String> targetUserIds = collectPumpUserIds(allUsers, user);
            String pumpName = resolvePumpName(user);

            try {
                TenantContext.setCurrentTenant(dbName);
                boolean filled = isDailyReportFilled(user, targetUserIds, reportDate);
                if (filled) {
                    byte[] pdfBytes = generateDailyReportPdf(user, targetUserIds, pumpName, reportDate);
                    sendReportPdfEmail(user, pumpName, reportDate, displayDate, pdfBytes);
                    log.info("Sent nightly Daily Report PDF to PUMP_MANAGER {} ({}) for date {}", user.getUsername(), email, reportDate);
                } else {
                    sendMissingReportReminderEmail(user, pumpName, displayDate);
                    log.info("Sent Daily Report reminder (not filled) to PUMP_MANAGER {} ({}) for date {}", user.getUsername(), email, reportDate);
                }
                notifiedCount++;
            } catch (Exception ex) {
                log.error("Failed nightly Daily Report job for manager id={} db={}: {}", user.getId(), dbName, ex.getMessage(), ex);
            } finally {
                TenantContext.clear();
            }
        }
        return notifiedCount;
    }

    public boolean isDailyReportFilled(DAOUser manager, List<String> targetUserIds, String reportDate) {
        Long pumpId = manager.getPumpId() != null ? manager.getPumpId() : manager.getId();
        try {
            if (dailyReportRepository != null && pumpId != null) {
                List<DailyReport> reports = dailyReportRepository.findByPumpIdAndReportDate(pumpId, reportDate);
                if (reports != null && !reports.isEmpty()) {
                    return true;
                }
            }
        } catch (Exception ignored) {}

        for (String uid : targetUserIds) {
            if (hasAnyItems(petrolSellRepository != null ? petrolSellRepository.findByDateAndUserId(reportDate, uid) : null)) return true;
            if (hasAnyItems(dieselSellRepository != null ? dieselSellRepository.findByDateAndUserId(reportDate, uid) : null)) return true;
            if (hasAnyItems(xpPetorlRepository != null ? xpPetorlRepository.findByDateAndUserId(reportDate, uid) : null)) return true;
            if (hasAnyItems(powerDieselRepository != null ? powerDieselRepository.findByDateAndUserId(reportDate, uid) : null)) return true;
            if (hasAnyItems(dailytotalRepository != null ? dailytotalRepository.findByDateAndUserId(reportDate, uid) : null)) return true;
            if (hasAnyItems(moneyDetailsRepository != null ? moneyDetailsRepository.findByDateAndUserId(reportDate, uid) : null)) return true;
        }
        return false;
    }

    public byte[] generateDailyReportPdf(DAOUser manager, List<String> targetUserIds, String pumpName, String reportDate) throws Exception {
        Context ctx = new Context();
        ctx.setVariable("pumpName", pumpName);
        ctx.setVariable("displayDate", formatDisplayDate(reportDate));

        List<Map<String, String>> petrolRows = new ArrayList<>();
        List<Map<String, String>> dieselRows = new ArrayList<>();
        List<Map<String, String>> xpRows = new ArrayList<>();
        List<Map<String, String>> powerRows = new ArrayList<>();

        double petrolLtrSum = 0.0, petrolRsSum = 0.0;
        double dieselLtrSum = 0.0, dieselRsSum = 0.0;
        double xpLtrSum = 0.0, xpRsSum = 0.0;
        double powerLtrSum = 0.0, powerRsSum = 0.0;

        for (String uid : targetUserIds) {
            List<PetrolSell> pList = petrolSellRepository != null ? petrolSellRepository.findByDateAndUserId(reportDate, uid) : null;
            if (pList != null) {
                for (PetrolSell p : pList) {
                    double[] m = resolveSales(p.getOpen_meter(), p.getClose_meter(), p.getTesting(), p.getTotal(), p.getPetrol_ltr());
                    double rs = parseDouble(p.getTotal_sell());
                    petrolLtrSum += m[2];
                    petrolRsSum += rs;
                    petrolRows.add(buildNozzleRow(p.getPump(), p.getOpen_meter(), p.getClose_meter(), m[1], p.getRate(), m[0], m[2], rs));
                }
            }
            List<Dieselsell> dList = dieselSellRepository != null ? dieselSellRepository.findByDateAndUserId(reportDate, uid) : null;
            if (dList != null) {
                for (Dieselsell d : dList) {
                    double[] m = resolveSales(d.getOpen_meter(), d.getClose_meter(), d.getTesting(), d.getTotal(), d.getDiesel_ltr());
                    double rs = parseDouble(d.getTotal_sell());
                    dieselLtrSum += m[2];
                    dieselRsSum += rs;
                    dieselRows.add(buildNozzleRow(d.getPump(), d.getOpen_meter(), d.getClose_meter(), m[1], d.getRate(), m[0], m[2], rs));
                }
            }
            List<xpPetrol> xList = xpPetorlRepository != null ? xpPetorlRepository.findByDateAndUserId(reportDate, uid) : null;
            if (xList != null) {
                for (xpPetrol xp : xList) {
                    double[] m = resolveSales(xp.getOpen_meter(), xp.getClose_meter(), xp.getTesting(), xp.getTotal(), xp.getXppetrol_ltr());
                    double rs = parseDouble(xp.getTotal_sell());
                    xpLtrSum += m[2];
                    xpRsSum += rs;
                    xpRows.add(buildNozzleRow(xp.getPump(), xp.getOpen_meter(), xp.getClose_meter(), m[1], xp.getRate(), m[0], m[2], rs));
                }
            }
            List<powerDiesel> pdList = powerDieselRepository != null ? powerDieselRepository.findByDateAndUserId(reportDate, uid) : null;
            if (pdList != null) {
                for (powerDiesel pd : pdList) {
                    double[] m = resolveSales(pd.getOpen_meter(), pd.getClose_meter(), pd.getTesting(), pd.getTotal(), pd.getPowerdiesel_ltr());
                    double rs = parseDouble(pd.getTotal_sell());
                    powerLtrSum += m[2];
                    powerRsSum += rs;
                    powerRows.add(buildNozzleRow(pd.getPump(), pd.getOpen_meter(), pd.getClose_meter(), m[1], pd.getRate(), m[0], m[2], rs));
                }
            }
        }

        ctx.setVariable("petrolRows", petrolRows);
        ctx.setVariable("dieselRows", dieselRows);
        ctx.setVariable("xpRows", xpRows);
        ctx.setVariable("powerRows", powerRows);
        ctx.setVariable("petrolSubTotalLtr", fmt(petrolLtrSum));
        ctx.setVariable("petrolSubTotalRs", fmt(petrolRsSum));
        ctx.setVariable("dieselSubTotalLtr", fmt(dieselLtrSum));
        ctx.setVariable("dieselSubTotalRs", fmt(dieselRsSum));
        ctx.setVariable("xpSubTotalLtr", fmt(xpLtrSum));
        ctx.setVariable("xpSubTotalRs", fmt(xpRsSum));
        ctx.setVariable("powerSubTotalLtr", fmt(powerLtrSum));
        ctx.setVariable("powerSubTotalRs", fmt(powerRsSum));

        // Cash Reconciliation (Denominations)
        int c2000 = 0, c500 = 0, c200 = 0, c100 = 0, c50 = 0, c20 = 0, c10 = 0;
        StringBuilder remarksBuilder = new StringBuilder();
        for (String uid : targetUserIds) {
            List<moneyDetails> mList = moneyDetailsRepository != null ? moneyDetailsRepository.findByDateAndUserId(reportDate, uid) : null;
            if (mList != null) {
                for (moneyDetails md : mList) {
                    c2000 += safeInt(md.getTwothousand());
                    c500 += safeInt(md.getFivehundred());
                    c200 += safeInt(md.getTwohundred());
                    c100 += safeInt(md.getOnehundred());
                    c50 += safeInt(md.getFifty());
                    c20 += safeInt(md.getTwenty());
                    c10 += safeInt(md.getTen());
                    if (md.getNote() != null && !md.getNote().trim().isEmpty()) {
                        if (remarksBuilder.length() > 0) remarksBuilder.append("; ");
                        remarksBuilder.append(md.getNote().trim());
                    }
                }
            }
        }
        double totalCashInHand = c2000 * 2000.0 + c500 * 500.0 + c200 * 200.0 + c100 * 100.0 + c50 * 50.0 + c20 * 20.0 + c10 * 10.0;
        List<Map<String, String>> denominations = Arrays.asList(
                denomRow("2000", c2000, c2000 * 2000.0),
                denomRow("500", c500, c500 * 500.0),
                denomRow("200", c200, c200 * 200.0),
                denomRow("100", c100, c100 * 100.0),
                denomRow("50", c50, c50 * 50.0),
                denomRow("20", c20, c20 * 20.0),
                denomRow("10", c10, c10 * 10.0)
        );
        ctx.setVariable("denominations", denominations);
        ctx.setVariable("totalCashInHand", fmt(totalCashInHand));
        ctx.setVariable("remarks", remarksBuilder.length() > 0 ? remarksBuilder.toString() : "-");

        // Back-page ledgers & totals (across pump users)
        List<Map<String, String>> jamaList = new ArrayList<>();
        List<Map<String, String>> bakiList = new ArrayList<>();
        List<Map<String, String>> kharchList = new ArrayList<>();
        List<Map<String, String>> atmList = new ArrayList<>();
        List<Map<String, String>> indirectIncomeList = new ArrayList<>();

        double totalJama = 0.0, totalBaki = 0.0, totalKharch = 0.0, totalAtm = 0.0, totalIndirectIncome = 0.0, totalOilSell = 0.0;

        for (String uid : targetUserIds) {
            List<Double> oilSums = oilSellRepository != null ? oilSellRepository.findOilsellSumByDate(reportDate, uid) : null;
            totalOilSell += safeDoubleListSum(oilSums);

            List<Object[]> jRows = jamabakiRepository != null ? jamabakiRepository.findByDateAndJamaGreaterThan(reportDate, uid) : null;
            if (jRows != null) {
                for (Object[] r : jRows) {
                    double amt = r.length > 1 ? objToDouble(r[1]) : 0.0;
                    totalJama += amt;
                    Map<String, String> row = new HashMap<>();
                    row.put("name", r.length > 0 && r[0] != null ? String.valueOf(r[0]) : "");
                    row.put("note", r.length > 2 && r[2] != null ? String.valueOf(r[2]) : "");
                    row.put("amount", fmt(amt));
                    jamaList.add(row);
                }
            }

            List<Object[]> bRows = jamabakiRepository != null ? jamabakiRepository.findByDateAndBakiGreaterThan(reportDate, uid) : null;
            if (bRows != null) {
                for (Object[] r : bRows) {
                    double amt = r.length > 1 ? objToDouble(r[1]) : 0.0;
                    totalBaki += amt;
                    String fuel = r.length > 3 && r[3] != null ? String.valueOf(r[3]) : "";
                    String ltr = r.length > 5 && r[5] != null ? String.valueOf(r[5]) : "";
                    Map<String, String> row = new HashMap<>();
                    row.put("name", r.length > 0 && r[0] != null ? String.valueOf(r[0]) : "");
                    row.put("fuelQty", !fuel.isEmpty() ? (fuel + (ltr.isEmpty() ? "" : " (" + ltr + ")")) : "-");
                    row.put("note", r.length > 2 && r[2] != null ? String.valueOf(r[2]) : "");
                    row.put("amount", fmt(amt));
                    bakiList.add(row);
                }
            }

            List<Object[]> kRows = kharchrepository != null ? kharchrepository.findbyDate(reportDate, uid) : null;
            if (kRows != null) {
                for (Object[] r : kRows) {
                    double amt = r.length > 1 ? objToDouble(r[1]) : 0.0;
                    totalKharch += amt;
                    Map<String, String> row = new HashMap<>();
                    row.put("type", r.length > 0 && r[0] != null ? String.valueOf(r[0]) : "");
                    row.put("note", r.length > 2 && r[2] != null ? String.valueOf(r[2]) : "");
                    row.put("amount", fmt(amt));
                    kharchList.add(row);
                }
            }

            List<Object[]> aRows = transactionRepository != null ? transactionRepository.findbyDate(reportDate, uid) : null;
            if (aRows != null) {
                for (Object[] r : aRows) {
                    double amt = r.length > 1 ? objToDouble(r[1]) : 0.0;
                    totalAtm += amt;
                    Map<String, String> row = new HashMap<>();
                    row.put("method", r.length > 0 && r[0] != null ? String.valueOf(r[0]) : "");
                    row.put("reference", r.length > 2 && r[2] != null ? String.valueOf(r[2]) : "");
                    row.put("amount", fmt(amt));
                    atmList.add(row);
                }
            }

            List<Object[]> incRows = loclcreditRepository != null ? loclcreditRepository.findbyDate(reportDate, uid) : null;
            if (incRows != null) {
                for (Object[] r : incRows) {
                    double credit = r.length > 0 ? objToDouble(r[0]) : 0.0;
                    double bal = r.length > 1 ? objToDouble(r[1]) : 0.0;
                    totalIndirectIncome += bal;
                    Map<String, String> row = new HashMap<>();
                    row.put("credit", fmt(credit));
                    row.put("balance", fmt(bal));
                    row.put("remark", r.length > 2 && r[2] != null ? String.valueOf(r[2]) : "-");
                    indirectIncomeList.add(row);
                }
            }
        }

        double totalFuelRs = petrolRsSum + dieselRsSum + xpRsSum + powerRsSum;

        // Inventory Monitoring & Purchases
        List<Map<String, String>> inventoryRows = new ArrayList<>();
        double petrolPurchaseLtr = 0.0;
        double dieselPurchaseLtr = 0.0;
        double totalGatt = 0.0;
        if (purchaseController != null) {
            ResponseEntity<List<TankStockDTO>> stockResp = purchaseController.getCurrentTankStock(reportDate, String.valueOf(manager.getId()));
            List<TankStockDTO> tanks = stockResp != null ? stockResp.getBody() : null;
            if (tanks != null) {
                for (TankStockDTO t : tanks) {
                    if ("petrol".equalsIgnoreCase(t.getFuelType())) petrolPurchaseLtr += t.getPurchaseQuantity();
                    if ("diesel".equalsIgnoreCase(t.getFuelType())) dieselPurchaseLtr += t.getPurchaseQuantity();
                    totalGatt += t.getGatt();
                    Map<String, String> inv = new HashMap<>();
                    inv.put("product", t.getTankName() != null ? t.getTankName() : t.getLabel());
                    inv.put("openingStock", fmt(t.getOpeningStock()));
                    inv.put("purchase", fmt(t.getPurchaseQuantity()));
                    inv.put("lossGain", t.getLossGain() != null ? fmt(t.getLossGain()) : "0.00");
                    inv.put("sales", fmt(t.getNetSalesQuantity()));
                    inv.put("closingStock", fmt(t.getCurrentStock()));
                    if (t.getDipMm() != null && t.getPhysicalStock() != null) {
                        inv.put("dipReading", t.getDipMm() + " (" + fmt(t.getPhysicalStock()) + ")");
                    } else if (t.getLastDipMm() != null && t.getLastDipStock() != null) {
                        inv.put("dipReading", t.getLastDipMm() + " (" + fmt(t.getLastDipStock()) + ") *");
                    } else {
                        inv.put("dipReading", "-");
                    }
                    inventoryRows.add(inv);
                }
            }
        }
        double expectedCash = totalFuelRs + totalOilSell + totalJama + totalIndirectIncome - totalAtm - totalKharch - totalBaki - totalGatt;
        double oilPurchaseLtr = sumOilPurchaseQty(reportDate, targetUserIds, manager.getPumpId());

        ctx.setVariable("totalJama", fmt(totalJama));
        ctx.setVariable("totalBaki", fmt(totalBaki));
        ctx.setVariable("totalKharch", fmt(totalKharch));
        ctx.setVariable("totalAtm", fmt(totalAtm));
        ctx.setVariable("totalOilSell", fmt(totalOilSell));
        ctx.setVariable("totalIndirectIncome", fmt(totalIndirectIncome));
        ctx.setVariable("petrolPurchaseLtr", fmt(petrolPurchaseLtr));
        ctx.setVariable("dieselPurchaseLtr", fmt(dieselPurchaseLtr));
        ctx.setVariable("oilPurchaseLtr", fmt(oilPurchaseLtr));
        ctx.setVariable("totalExpectedCash", fmt(expectedCash));
        ctx.setVariable("inventoryRows", inventoryRows);
        ctx.setVariable("jamaList", jamaList);
        ctx.setVariable("bakiList", bakiList);
        ctx.setVariable("kharchList", kharchList);
        ctx.setVariable("atmList", atmList);
        ctx.setVariable("indirectIncomeList", indirectIncomeList);

        String html = SHARED_TEMPLATE_ENGINE.process("DailySalesInventoryReport", ctx);
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        ITextRenderer renderer = new ITextRenderer();
        renderer.setDocumentFromString(html);
        renderer.layout();
        renderer.createPDF(outputStream);
        return outputStream.toByteArray();
    }

    protected void sendReportPdfEmail(DAOUser manager, String pumpName, String reportDate, String displayDate, byte[] pdfBytes) throws Exception {
        String managerName = resolveDisplayName(manager);
        String subject = "Daily Sales & Inventory Report - " + pumpName + " (" + displayDate + ")";
        String text = "Hello " + managerName + ", please find attached today's Daily Sales & Inventory Report PDF for " + pumpName + " (" + displayDate + ").";
        String html = "<p>Hello <b>" + escapeHtml(managerName) + "</b>,</p>"
                + "<p>Please find attached today's <b>Daily Sales &amp; Inventory Report</b> PDF for <b>" + escapeHtml(pumpName) + "</b> (" + displayDate + ").</p>"
                + "<p>Regards,<br/>Pump Management System</p>";

        MailjetRequest request = new MailjetRequest(Email.resource)
                .property(Email.FROMEMAIL, fromEmail)
                .property(Email.FROMNAME, "Pump Management")
                .property(Email.SUBJECT, subject)
                .property(Email.TEXTPART, text)
                .property(Email.HTMLPART, html)
                .property(Email.RECIPIENTS, new JSONArray().put(new JSONObject().put("Email", manager.getEmail().trim())))
                .property(Email.ATTACHMENTS, new JSONArray().put(new JSONObject()
                        .put("Content-type", "application/pdf")
                        .put("Filename", "Daily_Report_" + reportDate + ".pdf")
                        .put("content", Base64.getEncoder().encodeToString(pdfBytes))));

        dispatchMailjet(request, manager.getEmail().trim());
    }

    protected void sendMissingReportReminderEmail(DAOUser manager, String pumpName, String displayDate) throws Exception {
        String managerName = resolveDisplayName(manager);
        String subject = "Reminder: Today's Daily Report Not Filled - " + pumpName + " (" + displayDate + ")";
        String text = "Hello " + managerName + ", today's (" + displayDate + ") Daily Report for " + pumpName + " is not filled yet (null). Please fill today's Daily Report.";
        String html = "<p>Hello <b>" + escapeHtml(managerName) + "</b>,</p>"
                + "<p>Today's (<b>" + displayDate + "</b>) Daily Report for <b>" + escapeHtml(pumpName) + "</b> has <b>not been filled</b> yet.</p>"
                + "<p>Please fill today's Daily Report at your earliest convenience.</p>"
                + "<p>Regards,<br/>Pump Management System</p>";

        MailjetRequest request = new MailjetRequest(Email.resource)
                .property(Email.FROMEMAIL, fromEmail)
                .property(Email.FROMNAME, "Pump Management")
                .property(Email.SUBJECT, subject)
                .property(Email.TEXTPART, text)
                .property(Email.HTMLPART, html)
                .property(Email.RECIPIENTS, new JSONArray().put(new JSONObject().put("Email", manager.getEmail().trim())));

        dispatchMailjet(request, manager.getEmail().trim());
    }

    public void dispatchMailjet(MailjetRequest request, String recipientEmail) throws Exception {
        if (mailjetApiKey == null || mailjetApiKey.trim().isEmpty()
                || mailjetSecretKey == null || mailjetSecretKey.trim().isEmpty()) {
            log.warn("Mailjet credentials not configured; skipping email dispatch to {}", recipientEmail);
            return;
        }
        MailjetClient client = new MailjetClient(mailjetApiKey, mailjetSecretKey);
        MailjetResponse response = client.post(request);
        if (response.getStatus() != 200) {
            throw new IllegalStateException("Mailjet returned status " + response.getStatus() + " for " + recipientEmail);
        }
    }

    private List<String> collectPumpUserIds(List<DAOUser> allUsers, DAOUser manager) {
        List<String> ids = new ArrayList<>();
        if (manager.getId() != null) {
            ids.add(String.valueOf(manager.getId()));
        }
        if (manager.getPumpId() != null) {
            for (DAOUser u : allUsers) {
                if (u != null && u.isActive() && u.getId() != null && Objects.equals(manager.getPumpId(), u.getPumpId())) {
                    String s = String.valueOf(u.getId());
                    if (!ids.contains(s)) {
                        ids.add(s);
                    }
                }
            }
        }
        return ids;
    }

    private String resolvePumpName(DAOUser manager) {
        if (jdbcTemplate != null && manager.getPumpId() != null) {
            try {
                List<String> names = jdbcTemplate.query(
                        "SELECT pump_name FROM petrol_pump.pumps WHERE pump_id = ? LIMIT 1",
                        new Object[]{manager.getPumpId()},
                        (rs, rowNum) -> rs.getString("pump_name")
                );
                if (names != null && !names.isEmpty() && names.get(0) != null && !names.get(0).trim().isEmpty()) {
                    return names.get(0).trim();
                }
            } catch (Exception ignored) {}
        }
        if (manager.getFirstName() != null && !manager.getFirstName().trim().isEmpty()) {
            return manager.getFirstName().trim();
        }
        return manager.getUsername() != null ? manager.getUsername() : "Petrol Pump";
    }

    private double sumOilPurchaseQty(String date, List<String> targetUserIds, Long pumpId) {
        if (jdbcTemplate == null || targetUserIds == null || targetUserIds.isEmpty()) {
            return 0.0;
        }
        try {
            String placeholders = String.join(",", Collections.nCopies(targetUserIds.size(), "?"));
            List<Object> params = new ArrayList<>();
            params.add(date);
            params.addAll(targetUserIds);
            String pumpCond = "";
            if (pumpId != null) {
                pumpCond = " OR pump_id = ?";
                params.add(pumpId);
            }
            Double res = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(SUM(CAST(quantity AS DECIMAL(15,2))), 0) FROM oilpurchase WHERE date = ? AND (user_id IN (" + placeholders + ")" + pumpCond + ")",
                    params.toArray(),
                    Double.class
            );
            return res != null ? res : 0.0;
        } catch (Exception ignored) {
            return 0.0;
        }
    }

    private double[] resolveSales(String openMeterStr, String closeMeterStr, String testingStr, String totalStr, String ltrStr) {
        if (purchaseController != null) {
            double[] res = purchaseController.computeRowSalesMetrics(openMeterStr, closeMeterStr, testingStr, totalStr, ltrStr);
            if (res != null && res.length >= 3) {
                return res;
            }
        }
        double gross = parseDouble(totalStr);
        double testing = Math.max(0.0, parseDouble(testingStr));
        double net = Math.max(0.0, parseDouble(ltrStr));
        return new double[]{gross, testing, net};
    }

    private Map<String, String> buildNozzleRow(String pump, String open, String close, double testing, String rate, double gross, double net, double totalSell) {
        Map<String, String> row = new HashMap<>();
        row.put("pump", pump != null ? pump : "-");
        row.put("openMeter", open != null ? open : "0");
        row.put("closeMeter", close != null ? close : "0");
        row.put("testing", fmtPlain(testing));
        row.put("rate", fmt(parseDouble(rate)));
        row.put("grossSale", fmt(gross));
        row.put("netSale", fmt(net));
        row.put("totalSell", fmt(totalSell));
        return row;
    }

    private Map<String, String> denomRow(String label, int count, double amount) {
        Map<String, String> m = new HashMap<>();
        m.put("label", label);
        m.put("count", String.valueOf(count));
        m.put("amount", fmt(amount));
        return m;
    }

    private String resolveDisplayName(DAOUser user) {
        String full = ((user.getFirstName() != null ? user.getFirstName() : "") + " "
                + (user.getLastName() != null ? user.getLastName() : "")).trim();
        return !full.isEmpty() ? full : (user.getUsername() != null ? user.getUsername() : "Pump Manager");
    }

    private String formatDisplayDate(String isoDate) {
        try {
            return LocalDate.parse(isoDate).format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        } catch (Exception e) {
            return isoDate;
        }
    }

    private boolean hasAnyItems(List<?> list) {
        return list != null && !list.isEmpty();
    }

    private int safeInt(Integer v) {
        return v != null ? v : 0;
    }

    private double safeDoubleListSum(List<Double> list) {
        if (list == null) return 0.0;
        double s = 0.0;
        for (Double d : list) {
            if (d != null) s += d;
        }
        return s;
    }

    private double objToDouble(Object val) {
        if (val == null) return 0.0;
        if (val instanceof Number) return ((Number) val).doubleValue();
        return parseDouble(String.valueOf(val));
    }

    private double parseDouble(String val) {
        if (val == null || val.trim().isEmpty()) return 0.0;
        try {
            return Double.parseDouble(val.trim());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private String fmt(double val) {
        return new DecimalFormat("#,##0.00").format(val);
    }

    private String fmtPlain(double val) {
        return val == Math.floor(val) ? String.valueOf((long) val) : fmt(val);
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
