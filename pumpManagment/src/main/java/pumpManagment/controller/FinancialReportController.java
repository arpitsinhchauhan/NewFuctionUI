package pumpManagment.controller;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.xhtmlrenderer.pdf.ITextRenderer;
import pumpManagment.Entity.*;
import pumpManagment.model.DAOUser;
import pumpManagment.repository.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@CrossOrigin("*")
@RequestMapping("/portal/api/financial")
public class FinancialReportController {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private customerRepository CustomerRepository;

    @Autowired
    private jamabakiRepository JamabakiRepository;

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
    private PurchaseRepository purchaseRepository;

    @Autowired
    private extraPurchaseRepository extraPurchaseRepository;

    @Autowired
    private OilPurchaseRepository oilPurchaseRepository;

    @Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private static final TemplateEngine SHARED_TEMPLATE_ENGINE = createTemplateEngine();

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

    private DAOUser validateUserAndGet(String userIdStr) {
        if (userIdStr == null) return null;
        try {
            Long userId = Long.valueOf(userIdStr);
            Optional<DAOUser> userOpt = userRepository.findById(userId);
            if (userOpt.isPresent()) {
                DAOUser user = userOpt.get();
                String role = user.getRole();
                if ("DEVELOPER".equalsIgnoreCase(role) || "PUMP_MANAGER".equalsIgnoreCase(role)) {
                    return user;
                }
            }
        } catch (Exception e) {
            // Ignore
        }
        return null;
    }

    private List<String> getUserIdsForPump(DAOUser caller, Long targetPumpId) {
        List<String> userIds = new ArrayList<>();
        if ("DEVELOPER".equalsIgnoreCase(caller.getRole())) {
            if (targetPumpId != null) {
                List<DAOUser> pumpUsers = userRepository.findByPumpId(targetPumpId);
                for (DAOUser u : pumpUsers) {
                    userIds.add(String.valueOf(u.getId()));
                }
            } else {
                List<DAOUser> allUsers = userRepository.findAll();
                for (DAOUser u : allUsers) {
                    userIds.add(String.valueOf(u.getId()));
                }
            }
        } else if ("PUMP_MANAGER".equalsIgnoreCase(caller.getRole()) || "OWNER".equalsIgnoreCase(caller.getRole())) {
            userIds.add(String.valueOf(caller.getId()));
            List<DAOUser> employees = userRepository.findByManagerIdAndRole(caller.getId(), "EMPLOYEE");
            for (DAOUser emp : employees) {
                userIds.add(String.valueOf(emp.getId()));
            }
        } else {
            Long pumpId = caller.getPumpId();
            if (pumpId != null) {
                List<DAOUser> pumpUsers = userRepository.findByPumpId(pumpId);
                for (DAOUser u : pumpUsers) {
                    userIds.add(String.valueOf(u.getId()));
                }
            } else {
                userIds.add(String.valueOf(caller.getId()));
            }
        }
        return userIds;
    }

    // ================= CUSTOMER OUTSTANDING ENDPOINTS =================

    @GetMapping("/customer-outstanding")
    public ResponseEntity<?> getCustomerOutstanding(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) Double minAmount) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied or Invalid User");
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);
        List<customer> customers = new ArrayList<>();
        for (String uid : uids) {
            customers.addAll(CustomerRepository.findByUserId(uid));
        }

        // Deduplicate customers by name
        Map<String, customer> customerMap = new HashMap<>();
        for (customer c : customers) {
            if (c.getName() != null) {
                customerMap.put(c.getName().toLowerCase(), c);
            }
        }

        // Preload jamabaki records once per userId instead of inside the per-customer loop
        Map<String, List<jamabaki>> jamabakiByCustomer = new HashMap<>();
        for (String uid : uids) {
            List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
            if (jbList != null) {
                for (jamabaki jb : jbList) {
                    if (jb.getName() != null && !"INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                        jamabakiByCustomer
                                .computeIfAbsent(jb.getName().toLowerCase(), k -> new ArrayList<>())
                                .add(jb);
                    }
                }
            }
        }

        List<Map<String, Object>> resultList = new ArrayList<>();
        for (customer c : customerMap.values()) {
            if (customerName != null && !customerName.trim().isEmpty() &&
                    (c.getName() == null || !c.getName().toLowerCase().contains(customerName.toLowerCase()))) {
                continue;
            }

            double totalBaki = 0;
            double totalJama = 0;
            String lastPaymentDate = "";
            String lastVehicleNumber = c.getVehicleNumber();

            List<jamabaki> customerEntries = c.getName() != null
                    ? jamabakiByCustomer.getOrDefault(c.getName().toLowerCase(), Collections.emptyList())
                    : Collections.emptyList();
            for (jamabaki jb : customerEntries) {
                totalBaki += jb.getBaki();
                totalJama += jb.getJama();
                if (jb.getJama() > 0) {
                    if (lastPaymentDate.isEmpty() || (jb.getDate() != null && jb.getDate().compareTo(lastPaymentDate) > 0)) {
                        lastPaymentDate = jb.getDate();
                    }
                }
                if (jb.getBakiNote() != null && !jb.getBakiNote().isEmpty()) {
                    lastVehicleNumber = jb.getBakiNote();
                }
            }

            double outstanding = totalBaki - totalJama;
            if (minAmount != null && outstanding < minAmount) {
                continue;
            }

            Map<String, Object> map = new HashMap<>();
            map.put("id", c.getIdcustomer());
            map.put("customerName", c.getName());
            map.put("vehicleNumber", lastVehicleNumber != null ? lastVehicleNumber : "");
            map.put("mobileNumber", c.getPhone() != null ? c.getPhone() : "");
            map.put("outstandingAmount", outstanding);
            map.put("lastPaymentDate", lastPaymentDate);
            map.put("creditLimit", c.getCreditLimit() != null ? c.getCreditLimit() : 0.0);
            map.put("status", c.getStatus() != null ? c.getStatus() : (outstanding > 0 ? "Unpaid" : "Paid"));
            map.put("date", c.getDate());
            resultList.add(map);
        }

        return ResponseEntity.ok(resultList);
    }

    @PostMapping("/customer-outstanding")
    public ResponseEntity<?> saveCustomerOutstanding(
            @RequestParam String userId,
            @RequestBody Map<String, Object> body) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        String name = (String) body.get("customerName");
        String vehicleNumber = (String) body.get("vehicleNumber");
        String mobileNumber = (String) body.get("mobileNumber");
        Double creditLimit = body.get("creditLimit") != null ? Double.valueOf(body.get("creditLimit").toString()) : 0.0;
        String status = (String) body.get("status");
        Double outstandingAmount = body.get("outstandingAmount") != null ? Double.valueOf(body.get("outstandingAmount").toString()) : 0.0;

        // Check if customer already exists for this caller
        Optional<customer> opt = CustomerRepository.findByNameAndUserId(name, userId);
        customer c;
        if (opt.isPresent()) {
            c = opt.get();
        } else {
            c = new customer();
            c.setName(name);
            c.setUserId(userId);
            c.setDate(new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
        }
        c.setPhone(mobileNumber);
        c.setVehicleNumber(vehicleNumber);
        c.setCreditLimit(creditLimit);
        c.setStatus(status);
        c = CustomerRepository.save(c);

        // If outstanding amount is provided, save it as a jamabaki record
        if (outstandingAmount > 0) {
            jamabaki jb = new jamabaki();
            jb.setName(name);
            jb.setBaki(outstandingAmount);
            jb.setJama(0);
            jb.setBakiNote("Initial Outstanding");
            jb.setType("INITIAL");
            jb.setDate(new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
            jb.setUserId(userId);
            JamabakiRepository.save(jb);
        }

        return ResponseEntity.ok(c);
    }

    @DeleteMapping("/customer-outstanding/{id}")
    public ResponseEntity<?> deleteCustomerOutstanding(
            @RequestParam String userId,
            @PathVariable Integer id) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }
        Optional<customer> opt = CustomerRepository.findById(id);
        if (!opt.isPresent()) {
            return ResponseEntity.notFound().build();
        }
        CustomerRepository.deleteById(id);
        return ResponseEntity.ok(Collections.singletonMap("message", "Customer deleted successfully"));
    }

    // ================= INDIRECT INCOME ENDPOINTS =================

    @GetMapping("/indirect-income")
    public ResponseEntity<?> getIndirectIncome(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);
        List<Map<String, Object>> result = new ArrayList<>();

        for (String uid : uids) {
            List<jamabaki> list = JamabakiRepository.findByUserId(uid);
            for (jamabaki jb : list) {
                if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                    if (startDate != null && endDate != null && !startDate.isEmpty() && !endDate.isEmpty()) {
                        if (jb.getDate() == null || jb.getDate().compareTo(startDate) < 0 || jb.getDate().compareTo(endDate) > 0) {
                            continue;
                        }
                    }
                    Map<String, Object> map = new HashMap<>();
                    map.put("id", jb.getId());
                    map.put("incomeType", jb.getBakiNote() != null ? jb.getBakiNote() : "Other Income");
                    map.put("amount", jb.getJama());
                    map.put("date", jb.getDate());
                    map.put("description", jb.getJamaNote() != null ? jb.getJamaNote() : "");
                    result.add(map);
                }
            }
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/indirect-income")
    public ResponseEntity<?> saveIndirectIncome(
            @RequestParam String userId,
            @RequestBody Map<String, Object> body) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        String incomeType = (String) body.get("incomeType");
        Double amount = body.get("amount") != null ? Double.valueOf(body.get("amount").toString()) : 0.0;
        String date = (String) body.get("date");
        String description = (String) body.get("description");

        jamabaki jb = new jamabaki();
        jb.setName("Indirect Income");
        jb.setJama(amount);
        jb.setBaki(0.0);
        jb.setBakiNote(incomeType);
        jb.setJamaNote(description);
        jb.setType("INDIRECT_INCOME");
        jb.setDate(date != null && !date.isEmpty() ? date : new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
        jb.setUserId(userId);

        jamabaki saved = JamabakiRepository.save(jb);

        Map<String, Object> map = new HashMap<>();
        map.put("id", saved.getId());
        map.put("incomeType", saved.getBakiNote());
        map.put("amount", saved.getJama());
        map.put("date", saved.getDate());
        map.put("description", saved.getJamaNote());

        return ResponseEntity.ok(map);
    }

    @DeleteMapping("/indirect-income/{id}")
    public ResponseEntity<?> deleteIndirectIncome(
            @RequestParam String userId,
            @PathVariable Integer id) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }
        Optional<jamabaki> opt = JamabakiRepository.findById(id);
        if (!opt.isPresent()) {
            return ResponseEntity.notFound().build();
        }
        JamabakiRepository.deleteById(id);
        return ResponseEntity.ok(Collections.singletonMap("message", "Income deleted successfully"));
    }

    // ================= CREDIT DETAILS ENDPOINTS =================

    @GetMapping("/credit-details")
    public ResponseEntity<?> getCreditDetails(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);
        List<Map<String, Object>> result = new ArrayList<>();

        for (String uid : uids) {
            List<jamabaki> list = JamabakiRepository.findByUserId(uid);
            for (jamabaki jb : list) {
                // We identify credit details entries by having non-zero baki, and not being type = INDIRECT_INCOME or INITIAL
                if (jb.getBaki() > 0 && !"INDIRECT_INCOME".equalsIgnoreCase(jb.getType()) && !"INITIAL".equalsIgnoreCase(jb.getType())) {
                    if (startDate != null && endDate != null && !startDate.isEmpty() && !endDate.isEmpty()) {
                        if (jb.getDate() == null || jb.getDate().compareTo(startDate) < 0 || jb.getDate().compareTo(endDate) > 0) {
                            continue;
                        }
                    }
                    Map<String, Object> map = new HashMap<>();
                    map.put("id", jb.getId());
                    map.put("customerName", jb.getName());
                    map.put("vehicleNumber", jb.getBakiNote() != null ? jb.getBakiNote() : "");
                    map.put("fuelType", jb.getType() != null ? jb.getType() : "CREDIT");
                    double qty = 0;
                    try {
                        if (jb.getLtr() != null) qty = Double.parseDouble(jb.getLtr());
                    } catch (Exception e) {}
                    map.put("quantity", qty);
                    map.put("amount", jb.getBaki());
                    map.put("status", jb.getJamaNote() != null ? jb.getJamaNote() : "Pending");
                    map.put("date", jb.getDate());
                    result.add(map);
                }
            }
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/credit-details")
    public ResponseEntity<?> saveCreditDetails(
            @RequestParam String userId,
            @RequestBody Map<String, Object> body) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        String customerName = (String) body.get("customerName");
        String vehicleNumber = (String) body.get("vehicleNumber");
        String fuelType = (String) body.get("fuelType");
        Double quantity = body.get("quantity") != null ? Double.valueOf(body.get("quantity").toString()) : 0.0;
        Double amount = body.get("amount") != null ? Double.valueOf(body.get("amount").toString()) : 0.0;
        String status = (String) body.get("status");
        String date = (String) body.get("date");

        jamabaki jb = new jamabaki();
        jb.setName(customerName);
        jb.setBaki(amount);
        jb.setBakiNote(vehicleNumber);
        jb.setType(fuelType != null ? fuelType : "CREDIT");
        jb.setLtr(String.valueOf(quantity));
        jb.setRate(quantity > 0 ? String.valueOf(amount / quantity) : "0");
        jb.setJamaNote(status != null ? status : "Pending");
        jb.setJama("Paid".equalsIgnoreCase(status) ? amount : 0.0);
        jb.setDate(date != null && !date.isEmpty() ? date : new SimpleDateFormat("yyyy-MM-dd").format(new Date()));
        jb.setUserId(userId);

        jamabaki saved = JamabakiRepository.save(jb);

        Map<String, Object> map = new HashMap<>();
        map.put("id", saved.getId());
        map.put("customerName", saved.getName());
        map.put("vehicleNumber", saved.getBakiNote());
        map.put("fuelType", saved.getType());
        map.put("quantity", quantity);
        map.put("amount", saved.getBaki());
        map.put("status", saved.getJamaNote());
        map.put("date", saved.getDate());

        return ResponseEntity.ok(map);
    }

    @DeleteMapping("/credit-details/{id}")
    public ResponseEntity<?> deleteCreditDetails(
            @RequestParam String userId,
            @PathVariable Integer id) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }
        Optional<jamabaki> opt = JamabakiRepository.findById(id);
        if (!opt.isPresent()) {
            return ResponseEntity.notFound().build();
        }
        JamabakiRepository.deleteById(id);
        return ResponseEntity.ok(Collections.singletonMap("message", "Credit entry deleted successfully"));
    }

    // ================= DASHBOARD SUMMARY ENDPOINT =================

    @GetMapping("/dashboard-summary")
    public ResponseEntity<?> getDashboardSummary(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam String startDate,
            @RequestParam String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);

        double totalSales = 0;
        double totalExpenses = 0;
        double totalPurchases = 0;
        double totalIndirectIncome = 0;
        double totalOutstanding = 0;
        double totalCredit = 0;

        // Accumulate customer baki/jama totals during the single pass over jamabaki rows per user
        Map<String, double[]> customerTotalsMap = new HashMap<>();

        for (String uid : uids) {
            totalSales += getSalesForUser(uid, startDate, endDate);
            totalExpenses += getExpensesForUser(uid, startDate, endDate);
            totalPurchases += getPurchasesForUser(uid, startDate, endDate);

            // Sum Indirect Income & customer ledger from jamabaki in a single pass
            List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
            for (jamabaki jb : jbList) {
                if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                    if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                        totalIndirectIncome += jb.getJama();
                    }
                } else {
                    if (jb.getBaki() > 0 && !"INITIAL".equalsIgnoreCase(jb.getType())) {
                        if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                            totalCredit += jb.getBaki();
                        }
                    }
                    if (jb.getName() != null) {
                        double[] totals = customerTotalsMap.computeIfAbsent(jb.getName().toLowerCase(), k -> new double[2]);
                        totals[0] += jb.getBaki();
                        totals[1] += jb.getJama();
                    }
                }
            }
        }

        // Sum Customer Outstanding dynamically using pre-aggregated customerTotalsMap
        List<customer> customers = new ArrayList<>();
        for (String uid : uids) {
            customers.addAll(CustomerRepository.findByUserId(uid));
        }
        Map<String, customer> customerMap = new HashMap<>();
        for (customer c : customers) {
            if (c.getName() != null) {
                customerMap.put(c.getName().toLowerCase(), c);
            }
        }
        for (customer c : customerMap.values()) {
            double[] totals = c.getName() != null ? customerTotalsMap.get(c.getName().toLowerCase()) : null;
            if (totals != null) {
                double outstanding = totals[0] - totals[1];
                if (outstanding > 0) {
                    totalOutstanding += outstanding;
                }
            }
        }

        double netProfit = totalSales + totalIndirectIncome - totalExpenses - totalPurchases;

        // Calculate Monthly Profit
        double monthlyProfit = 0;
        try {
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.DAY_OF_MONTH, 1);
            String firstDayOfMonth = new SimpleDateFormat("yyyy-MM-dd").format(cal.getTime());
            String today = new SimpleDateFormat("yyyy-MM-dd").format(new Date());

            double mSales = 0, mExpenses = 0, mPurchases = 0, mIncome = 0;
            for (String uid : uids) {
                mSales += getSalesForUser(uid, firstDayOfMonth, today);
                mExpenses += getExpensesForUser(uid, firstDayOfMonth, today);
                mPurchases += getPurchasesForUser(uid, firstDayOfMonth, today);

                List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
                for (jamabaki jb : jbList) {
                    if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                        if (jb.getDate() != null && jb.getDate().compareTo(firstDayOfMonth) >= 0 && jb.getDate().compareTo(today) <= 0) {
                            mIncome += jb.getJama();
                        }
                    }
                }
            }
            monthlyProfit = mSales + mIncome - mExpenses - mPurchases;
        } catch (Exception e) {
            // Ignore
        }

        Map<String, Object> summary = new HashMap<>();
        summary.put("totalSales", totalSales);
        summary.put("totalExpenses", totalExpenses);
        summary.put("totalPurchases", totalPurchases);
        summary.put("totalIndirectIncome", totalIndirectIncome);
        summary.put("totalOutstanding", totalOutstanding);
        summary.put("totalCredit", totalCredit);
        summary.put("netProfit", netProfit);
        summary.put("monthlyProfit", monthlyProfit);

        return ResponseEntity.ok(summary);
    }

    @GetMapping("/charts")
    public ResponseEntity<?> getChartsData(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam String startDate,
            @RequestParam String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access Denied");
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);

        Map<String, Double> dailyProfitMap = new TreeMap<>();
        Map<String, Double> expenseBreakdownMap = new HashMap<>();

        if (jdbcTemplate != null && !uids.isEmpty()) {
            // Load expenses breakdown & daily sums in batch queries for the requested date range
            Map<String, Double> expensesByDate = new HashMap<>();
            List<Object[]> expensesList = kharchrepository.getExpenseSummaryForUsers(startDate, endDate, uids);
            if (expensesList != null) {
                for (Object[] expObj : expensesList) {
                    if (expObj != null && expObj.length >= 3) {
                        String expDate = expObj[0] != null ? String.valueOf(expObj[0]) : null;
                        String category = expObj[1] != null ? String.valueOf(expObj[1]) : "Other";
                        double val = (expObj[2] instanceof Number) ? ((Number) expObj[2]).doubleValue() : 0.0;
                        expenseBreakdownMap.put(category, expenseBreakdownMap.getOrDefault(category, 0.0) + val);
                        if (expDate != null) {
                            expensesByDate.put(expDate, expensesByDate.getOrDefault(expDate, 0.0) + val);
                        }
                    }
                }
            }

            Map<String, Double> salesByDate = new HashMap<>();
            Map<String, Double> purchasesByDate = new HashMap<>();
            String placeholders = uids.stream().map(u -> "?").collect(Collectors.joining(","));
            Object[] rangeParams = new Object[uids.size() + 2];
            rangeParams[0] = startDate;
            rangeParams[1] = endDate;
            for (int i = 0; i < uids.size(); i++) {
                rangeParams[i + 2] = uids.get(i);
            }

            accumulateDailySums(salesByDate, "SELECT `date`, COALESCE(SUM(total_sell), 0) FROM petrolsell WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") GROUP BY `date`", rangeParams);
            accumulateDailySums(salesByDate, "SELECT `date`, COALESCE(SUM(total_sell), 0) FROM dieselsell WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") GROUP BY `date`", rangeParams);
            accumulateDailySums(salesByDate, "SELECT `date`, COALESCE(SUM(price), 0) FROM oilsell WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") GROUP BY `date`", rangeParams);
            accumulateDailySums(salesByDate, "SELECT `date`, COALESCE(SUM(total_sell), 0) FROM xppetrol WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") GROUP BY `date`", rangeParams);
            accumulateDailySums(salesByDate, "SELECT `date`, COALESCE(SUM(total_sell), 0) FROM powerdiesel WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") GROUP BY `date`", rangeParams);

            accumulateDailySums(purchasesByDate, "SELECT `date`, COALESCE(SUM(total_purchase), 0) FROM purchase WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") AND `type` IN ('petrol', 'Diesel', 'diesel', 'Petrol') GROUP BY `date`", rangeParams);
            accumulateDailySums(purchasesByDate, "SELECT `date`, COALESCE(SUM(net_amount), 0) FROM oilpurchase WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") AND `type` = 'oil' GROUP BY `date`", rangeParams);
            accumulateDailySums(purchasesByDate, "SELECT `date`, COALESCE(SUM(extra_total_purchase), 0) FROM extrapurchases WHERE `date` BETWEEN ? AND ? AND user_id IN (" + placeholders + ") AND `extra_type` IN ('XP Petrol', 'Power Diesel') GROUP BY `date`", rangeParams);

            try {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");
                Date start = sdf.parse(startDate);
                Date end = sdf.parse(endDate);
                Calendar c = Calendar.getInstance();
                c.setTime(start);
                while (!c.getTime().after(end)) {
                    String currDate = sdf.format(c.getTime());
                    double profit = salesByDate.getOrDefault(currDate, 0.0)
                            - purchasesByDate.getOrDefault(currDate, 0.0)
                            - expensesByDate.getOrDefault(currDate, 0.0);
                    dailyProfitMap.put(currDate, dailyProfitMap.getOrDefault(currDate, 0.0) + profit);
                    c.add(Calendar.DATE, 1);
                }
            } catch (Exception e) {}

            for (String uid : uids) {
                List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
                for (jamabaki jb : jbList) {
                    if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                        if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                            dailyProfitMap.put(jb.getDate(), dailyProfitMap.getOrDefault(jb.getDate(), 0.0) + jb.getJama());
                        }
                    }
                }
            }
        } else {
            for (String uid : uids) {
                // Expenses breakdown for the selected date range
                Map<String, Double> expensesByDate = new HashMap<>();
                List<Object[]> expensesList = kharchrepository.getExpenseSummary(startDate, endDate, uid);
                if (expensesList != null) {
                    for (Object[] expObj : expensesList) {
                        if (expObj != null && expObj.length >= 3) {
                            String expDate = expObj[0] != null ? String.valueOf(expObj[0]) : null;
                            String category = expObj[1] != null ? String.valueOf(expObj[1]) : "Other";
                            double val = (expObj[2] instanceof Number) ? ((Number) expObj[2]).doubleValue() : 0.0;
                            expenseBreakdownMap.put(category, expenseBreakdownMap.getOrDefault(category, 0.0) + val);
                            if (expDate != null) {
                                expensesByDate.put(expDate, expensesByDate.getOrDefault(expDate, 0.0) + val);
                            }
                        }
                    }
                }

                // Daily sales/purchases/expenses to construct daily profit
                try {
                    SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");
                    Date start = sdf.parse(startDate);
                    Date end = sdf.parse(endDate);
                    Calendar c = Calendar.getInstance();
                    c.setTime(start);
                    while (!c.getTime().after(end)) {
                        String currDate = sdf.format(c.getTime());
                        double sales = getSalesForUser(uid, currDate, currDate);
                        double purchases = getPurchasesForUser(uid, currDate, currDate);
                        double dayExpenses = expensesByDate.getOrDefault(currDate, 0.0);
                        double profit = sales - purchases - dayExpenses;
                        dailyProfitMap.put(currDate, dailyProfitMap.getOrDefault(currDate, 0.0) + profit);
                        c.add(Calendar.DATE, 1);
                    }
                } catch (Exception e) {}

                // Add Indirect Income to daily profit
                List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
                for (jamabaki jb : jbList) {
                    if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                        if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                            dailyProfitMap.put(jb.getDate(), dailyProfitMap.getOrDefault(jb.getDate(), 0.0) + jb.getJama());
                        }
                    }
                }
            }
        }

        List<Map<String, Object>> dailyProfitList = new ArrayList<>();
        dailyProfitMap.forEach((date, profit) -> {
            Map<String, Object> m = new HashMap<>();
            m.put("date", date);
            m.put("profit", profit);
            dailyProfitList.add(m);
        });

        List<Map<String, Object>> expenseBreakdownList = new ArrayList<>();
        expenseBreakdownMap.forEach((category, amount) -> {
            Map<String, Object> m = new HashMap<>();
            m.put("category", category);
            m.put("amount", amount);
            expenseBreakdownList.add(m);
        });

        Map<String, Double> monthlyProfitMap = new TreeMap<>();
        dailyProfitMap.forEach((date, profit) -> {
            String month = date.substring(0, 7); // yyyy-MM
            monthlyProfitMap.put(month, monthlyProfitMap.getOrDefault(month, 0.0) + profit);
        });

        List<Map<String, Object>> monthlyProfitList = new ArrayList<>();
        monthlyProfitMap.forEach((month, profit) -> {
            Map<String, Object> m = new HashMap<>();
            m.put("month", month);
            m.put("profit", profit);
            monthlyProfitList.add(m);
        });

        Map<String, Object> response = new HashMap<>();
        response.put("dailyProfit", dailyProfitList);
        response.put("monthlyProfit", monthlyProfitList);
        response.put("expenseBreakdown", expenseBreakdownList);

        return ResponseEntity.ok(response);
    }

    // ================= HELPERS FOR SUMMARY CALCULATIONS =================

    private void accumulateDailySums(Map<String, Double> target, String sql, Object[] params) {
        try {
            jdbcTemplate.query(sql, params, rs -> {
                String d = rs.getString(1);
                double val = rs.getDouble(2);
                if (d != null) {
                    target.put(d, target.getOrDefault(d, 0.0) + val);
                }
            });
        } catch (Exception ignored) {}
    }

    private double getSalesForUser(String userId, String startDate, String endDate) {
        double val = 0;
        try {
            val += Optional.ofNullable(petrolSellRepository.getTotalPetrolSellBetweenDates(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(dieselSellRepository.getTotalDieselSellBetweenDates(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(oilSellRepository.getTotalOilSellBetweenDates(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(xpPetorlRepository.getTotalXpPetrolSellBetweenDates(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(powerDieselRepository.getTotalDieselSellBetweenDates(startDate, endDate, userId)).orElse(0.0);
        } catch (Exception e) {}
        return val;
    }

    private double getExpensesForUser(String userId, String startDate, String endDate) {
        double val = 0;
        try {
            List<Object[]> list = kharchrepository.getExpenseSummary(startDate, endDate, userId);
            if (list != null) {
                for (Object[] obj : list) {
                    if (obj != null && obj.length >= 3 && obj[2] != null) {
                        if (obj[2] instanceof Number) {
                            val += ((Number) obj[2]).doubleValue();
                        } else {
                            try {
                                val += Double.parseDouble(String.valueOf(obj[2]));
                            } catch (Exception ignored) {}
                        }
                    }
                }
            }
        } catch (Exception e) {}
        return val;
    }

    private double getPurchasesForUser(String userId, String startDate, String endDate) {
        double val = 0;
        try {
            val += Optional.ofNullable(purchaseRepository.findPetrolTotalPurchase(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(purchaseRepository.findDieselTotalPurchase(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(oilPurchaseRepository.findOilTotalPurchase(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(extraPurchaseRepository.findXpPetrolTotalPurchase(startDate, endDate, userId)).orElse(0.0);
            val += Optional.ofNullable(extraPurchaseRepository.findPowerDieselTotalPurchase(startDate, endDate, userId)).orElse(0.0);
        } catch (Exception e) {}
        return val;
    }

    // ================= EXPORTS =================

    @GetMapping("/export/excel")
    public ResponseEntity<byte[]> exportExcel(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam String startDate,
            @RequestParam String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);

        try (Workbook workbook = new XSSFWorkbook()) {
            CellStyle headerStyle = workbook.createCellStyle();
            Font font = workbook.createFont();
            font.setBold(true);
            headerStyle.setFont(font);

            CellStyle secStyle = workbook.createCellStyle();
            Font secFont = workbook.createFont();
            secFont.setBold(true);
            secFont.setFontHeightInPoints((short) 11);
            secStyle.setFont(secFont);

            Map<String, String> userNames = new HashMap<>();
            for (String uid : uids) {
                try {
                    DAOUser u = userRepository.findById(Long.parseLong(uid)).orElse(null);
                    if (u != null) {
                        String name = (u.getFirstName() != null ? u.getFirstName() : "") + " " + (u.getLastName() != null ? u.getLastName() : "");
                        userNames.put(uid, name.trim().isEmpty() ? u.getUsername() : name.trim());
                    }
                } catch (Exception ignored) {}
            }

            // ================= SHEET 1: EMPLOYEE FUEL SALES =================
            Sheet salesSheet = workbook.createSheet("Employee Fuel Sales");
            Row salesHeader = salesSheet.createRow(0);
            String[] sCols = {"Date", "Employee", "Shift", "Fuel Type", "Nozzle/Meter", "Opening Meter", "Closing Meter", "Testing (L)", "Sale (L)", "Net Sale (L)", "Rate (₹)", "Total Amount (₹)"};
            for (int i = 0; i < sCols.length; i++) {
                Cell c = salesHeader.createCell(i);
                c.setCellValue(sCols[i]);
                c.setCellStyle(headerStyle);
            }

            int sIdx = 1;

            class FuelSaleRecord {
                String date;
                String employee;
                String shift;
                String fuelType;
                String nozzle;
                double openMeter;
                double closeMeter;
                double testing;
                double sale;
                double netSale;
                double rate;
                double total;
            }

            List<FuelSaleRecord> allSales = new ArrayList<>();

            // 1. Petrol
            List<PetrolSell> pList = petrolSellRepository.findSalesForExport(startDate, endDate, uids);
            for (PetrolSell p : pList) {
                FuelSaleRecord r = new FuelSaleRecord();
                r.date = p.getDate() != null ? p.getDate() : "";
                String emp = (p.getEmployeeName() != null && !p.getEmployeeName().trim().isEmpty()) ? p.getEmployeeName().trim() : userNames.getOrDefault(p.getUserId(), p.getUserId());
                r.employee = emp != null ? emp : "N/A";
                r.shift = p.getShift() != null ? p.getShift() : "Morning";
                r.fuelType = "Petrol";
                r.nozzle = p.getPump() != null ? p.getPump() : "Petrol Pump";
                try { r.openMeter = Double.parseDouble(p.getOpen_meter()); } catch (Exception ignored) {}
                try { r.closeMeter = Double.parseDouble(p.getClose_meter()); } catch (Exception ignored) {}
                try { r.testing = Double.parseDouble(p.getTesting()); } catch (Exception ignored) {}
                try { r.sale = Double.parseDouble(p.getTotal()); } catch (Exception ignored) {}
                try { r.netSale = Double.parseDouble(p.getPetrol_ltr()); } catch (Exception ignored) {}
                try { r.rate = Double.parseDouble(p.getRate()); } catch (Exception ignored) {}
                try { r.total = Double.parseDouble(p.getTotal_sell()); } catch (Exception ignored) {}
                allSales.add(r);
            }

            // 2. Diesel
            List<Dieselsell> dList = dieselSellRepository.findSalesForExport(startDate, endDate, uids);
            for (Dieselsell d : dList) {
                FuelSaleRecord r = new FuelSaleRecord();
                r.date = d.getDate() != null ? d.getDate() : "";
                String emp = (d.getEmployeeName() != null && !d.getEmployeeName().trim().isEmpty()) ? d.getEmployeeName().trim() : userNames.getOrDefault(d.getUserId(), d.getUserId());
                r.employee = emp != null ? emp : "N/A";
                r.shift = d.getShift() != null ? d.getShift() : "Morning";
                r.fuelType = "Diesel";
                r.nozzle = d.getPump() != null ? d.getPump() : "Diesel Pump";
                try { r.openMeter = Double.parseDouble(d.getOpen_meter()); } catch (Exception ignored) {}
                try { r.closeMeter = Double.parseDouble(d.getClose_meter()); } catch (Exception ignored) {}
                try { r.testing = Double.parseDouble(d.getTesting()); } catch (Exception ignored) {}
                try { r.sale = Double.parseDouble(d.getTotal()); } catch (Exception ignored) {}
                try { r.netSale = Double.parseDouble(d.getDiesel_ltr()); } catch (Exception ignored) {}
                try { r.rate = Double.parseDouble(d.getRate()); } catch (Exception ignored) {}
                try { r.total = Double.parseDouble(d.getTotal_sell()); } catch (Exception ignored) {}
                allSales.add(r);
            }

            // 3. XP Petrol
            List<xpPetrol> xpList = xpPetorlRepository.findSalesForExport(startDate, endDate, uids);
            for (xpPetrol xp : xpList) {
                FuelSaleRecord r = new FuelSaleRecord();
                r.date = xp.getDate() != null ? xp.getDate() : "";
                String emp = (xp.getEmployeeName() != null && !xp.getEmployeeName().trim().isEmpty()) ? xp.getEmployeeName().trim() : userNames.getOrDefault(xp.getUserId(), xp.getUserId());
                r.employee = emp != null ? emp : "N/A";
                r.shift = xp.getShift() != null ? xp.getShift() : "Morning";
                r.fuelType = "XP Petrol";
                r.nozzle = xp.getPump() != null ? xp.getPump() : "XP Petrol Pump";
                try { r.openMeter = Double.parseDouble(xp.getOpen_meter()); } catch (Exception ignored) {}
                try { r.closeMeter = Double.parseDouble(xp.getClose_meter()); } catch (Exception ignored) {}
                try { r.testing = Double.parseDouble(xp.getTesting()); } catch (Exception ignored) {}
                try { r.sale = Double.parseDouble(xp.getTotal()); } catch (Exception ignored) {}
                try { r.netSale = Double.parseDouble(xp.getXppetrol_ltr()); } catch (Exception ignored) {}
                try { r.rate = Double.parseDouble(xp.getRate()); } catch (Exception ignored) {}
                try { r.total = Double.parseDouble(xp.getTotal_sell()); } catch (Exception ignored) {}
                allSales.add(r);
            }

            // 4. Power Diesel
            List<powerDiesel> pdList = powerDieselRepository.findSalesForExport(startDate, endDate, uids);
            for (powerDiesel pd : pdList) {
                FuelSaleRecord r = new FuelSaleRecord();
                r.date = pd.getDate() != null ? pd.getDate() : "";
                String emp = (pd.getEmployeeName() != null && !pd.getEmployeeName().trim().isEmpty()) ? pd.getEmployeeName().trim() : userNames.getOrDefault(pd.getUserId(), pd.getUserId());
                r.employee = emp != null ? emp : "N/A";
                r.shift = pd.getShift() != null ? pd.getShift() : "Morning";
                r.fuelType = "Power Diesel";
                r.nozzle = pd.getPump() != null ? pd.getPump() : "Power Diesel Pump";
                try { r.openMeter = Double.parseDouble(pd.getOpen_meter()); } catch (Exception ignored) {}
                try { r.closeMeter = Double.parseDouble(pd.getClose_meter()); } catch (Exception ignored) {}
                try { r.testing = Double.parseDouble(pd.getTesting()); } catch (Exception ignored) {}
                try { r.sale = Double.parseDouble(pd.getTotal()); } catch (Exception ignored) {}
                try { r.netSale = Double.parseDouble(pd.getPowerdiesel_ltr()); } catch (Exception ignored) {}
                try { r.rate = Double.parseDouble(pd.getRate()); } catch (Exception ignored) {}
                try { r.total = Double.parseDouble(pd.getTotal_sell()); } catch (Exception ignored) {}
                allSales.add(r);
            }

            allSales.sort((a, b) -> {
                int c = a.date.compareTo(b.date);
                if (c != 0) return c;
                int f = a.fuelType.compareTo(b.fuelType);
                if (f != 0) return f;
                int n = a.nozzle.compareTo(b.nozzle);
                if (n != 0) return n;
                return Double.compare(a.openMeter, b.openMeter);
            });

            for (FuelSaleRecord r : allSales) {
                Row row = salesSheet.createRow(sIdx++);
                row.createCell(0).setCellValue(r.date);
                row.createCell(1).setCellValue(r.employee);
                row.createCell(2).setCellValue(r.shift);
                row.createCell(3).setCellValue(r.fuelType);
                row.createCell(4).setCellValue(r.nozzle);
                row.createCell(5).setCellValue(r.openMeter);
                row.createCell(6).setCellValue(r.closeMeter);
                row.createCell(7).setCellValue(r.testing);
                row.createCell(8).setCellValue(r.sale);
                row.createCell(9).setCellValue(r.netSale);
                row.createCell(10).setCellValue(r.rate);
                row.createCell(11).setCellValue(r.total);
            }

            // Daily Nozzle Summary
            sIdx++;
            Row sumTitleRow = salesSheet.createRow(sIdx++);
            Cell sumTitle = sumTitleRow.createCell(0);
            sumTitle.setCellValue("DAILY NOZZLE FINANCIAL SUMMARY (First Open to Final Close)");
            sumTitle.setCellStyle(secStyle);

            Row sumHeader = salesSheet.createRow(sIdx++);
            String[] sumCols = {"Date", "Fuel Type", "Nozzle/Meter", "Daily Opening", "Daily Closing", "Daily Meter Sale (L)", "Total Testing (L)", "Total Net Sale (L)", "Total Amount (₹)"};
            for (int i = 0; i < sumCols.length; i++) {
                Cell c = sumHeader.createCell(i);
                c.setCellValue(sumCols[i]);
                c.setCellStyle(headerStyle);
            }

            // Group by Date + FuelType + Nozzle
            Map<String, List<FuelSaleRecord>> groupedByNozzle = new LinkedHashMap<>();
            for (FuelSaleRecord r : allSales) {
                String key = r.date + "||" + r.fuelType + "||" + r.nozzle;
                groupedByNozzle.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
            }

            for (Map.Entry<String, List<FuelSaleRecord>> entry : groupedByNozzle.entrySet()) {
                String[] parts = entry.getKey().split("\\|\\|");
                String dDate = parts[0];
                String dFuel = parts[1];
                String dNozzle = parts[2];
                List<FuelSaleRecord> list = entry.getValue();

                double firstOpen = list.get(0).openMeter;
                double finalClose = list.get(list.size() - 1).closeMeter;
                double meterSale = finalClose - firstOpen;
                double totalTesting = list.stream().mapToDouble(x -> x.testing).sum();
                double totalNetSale = list.stream().mapToDouble(x -> x.netSale).sum();
                double totalAmt = list.stream().mapToDouble(x -> x.total).sum();

                Row sr = salesSheet.createRow(sIdx++);
                sr.createCell(0).setCellValue(dDate);
                sr.createCell(1).setCellValue(dFuel);
                sr.createCell(2).setCellValue(dNozzle);
                sr.createCell(3).setCellValue(firstOpen);
                sr.createCell(4).setCellValue(finalClose);
                sr.createCell(5).setCellValue(meterSale);
                sr.createCell(6).setCellValue(totalTesting);
                sr.createCell(7).setCellValue(totalNetSale);
                sr.createCell(8).setCellValue(totalAmt);
            }

            for (int i = 0; i < sCols.length; i++) {
                salesSheet.autoSizeColumn(i);
            }

            // ================= SHEET 2: PURCHASE ENTRIES =================
            Sheet purSheet = workbook.createSheet("Purchase Entries");
            Row purHeader = purSheet.createRow(0);
            String[] pCols = {"Date", "Supplier", "Invoice No", "Tanker No", "Fuel Type", "Quantity (L)", "Base Total (₹)", "VAT (₹)", "Cess (₹)", "JTC %", "Total Purchase (₹)"};
            for (int i = 0; i < pCols.length; i++) {
                Cell c = purHeader.createCell(i);
                c.setCellValue(pCols[i]);
                c.setCellStyle(headerStyle);
            }

            Long effPump = (pumpId != null) ? pumpId : caller.getPumpId();
            List<Purchase> purchases = purchaseRepository.findPurchasesForExport(startDate, endDate, uids, effPump);

            int pIdx = 1;
            double totPetrolQty = 0.0;
            double totDieselQty = 0.0;
            double totPurAmt = 0.0;

            for (Purchase p : purchases) {
                Row r = purSheet.createRow(pIdx++);
                r.createCell(0).setCellValue(p.getDate() != null ? p.getDate() : "");
                r.createCell(1).setCellValue(p.getSupplier() != null ? p.getSupplier() : "");
                r.createCell(2).setCellValue(p.getInvoiceNumber() != null ? p.getInvoiceNumber() : (p.getSkuNumber() != null ? p.getSkuNumber() : ""));
                r.createCell(3).setCellValue(p.getTankerNumber() != null ? p.getTankerNumber() : "");
                r.createCell(4).setCellValue(p.getType() != null ? p.getType() : "");

                double qty = 0;
                try { qty = Double.parseDouble(p.getQuantity()); } catch (Exception ignored) {}
                r.createCell(5).setCellValue(qty);

                double baseTot = 0;
                try { baseTot = Double.parseDouble(p.getTotal()); } catch (Exception ignored) {}
                r.createCell(6).setCellValue(baseTot);

                double vat = 0;
                try { vat = Double.parseDouble(p.getVat()); } catch (Exception ignored) {}
                r.createCell(7).setCellValue(vat);

                double cess = 0;
                try { cess = Double.parseDouble(p.getCess()); } catch (Exception ignored) {}
                r.createCell(8).setCellValue(cess);

                double jtc = 0;
                try { jtc = Double.parseDouble(p.getJtcpercentage()); } catch (Exception ignored) {}
                r.createCell(9).setCellValue(jtc);

                double tot = p.getTotal_purchase();
                r.createCell(10).setCellValue(tot);

                totPurAmt += tot;
                if ("petrol".equalsIgnoreCase(p.getType())) {
                    totPetrolQty += qty;
                } else if ("diesel".equalsIgnoreCase(p.getType())) {
                    totDieselQty += qty;
                }
            }

            pIdx++;
            Row ptRow = purSheet.createRow(pIdx++);
            ptRow.createCell(4).setCellValue("Total Petrol Purchase");
            ptRow.getCell(4).setCellStyle(headerStyle);
            ptRow.createCell(5).setCellValue(totPetrolQty + " L");
            ptRow.getCell(5).setCellStyle(headerStyle);

            Row dtRow = purSheet.createRow(pIdx++);
            dtRow.createCell(4).setCellValue("Total Diesel Purchase");
            dtRow.getCell(4).setCellStyle(headerStyle);
            dtRow.createCell(5).setCellValue(totDieselQty + " L");
            dtRow.getCell(5).setCellStyle(headerStyle);

            Row amtRow = purSheet.createRow(pIdx++);
            amtRow.createCell(4).setCellValue("Grand Total Purchase Value");
            amtRow.getCell(4).setCellStyle(headerStyle);
            amtRow.createCell(10).setCellValue(totPurAmt);
            amtRow.getCell(10).setCellStyle(headerStyle);

            for (int i = 0; i < pCols.length; i++) {
                purSheet.autoSizeColumn(i);
            }

            // ================= SHEET 3: PROFIT & LOSS =================
            Sheet plSheet = workbook.createSheet("Profit & Loss");
            Row header = plSheet.createRow(0);
            header.createCell(0).setCellValue("Metric");
            header.createCell(1).setCellValue("Value (INR)");
            header.getCell(0).setCellStyle(headerStyle);
            header.getCell(1).setCellStyle(headerStyle);

            double sales = 0, expenses = 0, purchasesSum = 0, indirectIncome = 0;
            // Preload jamabaki rows once per userId for P&L, Customer Outstanding, and Indirect Income sheets
            List<jamabaki> indirectIncomeRows = new ArrayList<>();
            Map<String, List<jamabaki>> jamabakiByCustomer = new HashMap<>();
            for (String uid : uids) {
                sales += getSalesForUser(uid, startDate, endDate);
                expenses += getExpensesForUser(uid, startDate, endDate);
                purchasesSum += getPurchasesForUser(uid, startDate, endDate);

                List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
                if (jbList != null) {
                    for (jamabaki jb : jbList) {
                        if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                            if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                                indirectIncome += jb.getJama();
                                indirectIncomeRows.add(jb);
                            }
                        } else if (jb.getName() != null) {
                            jamabakiByCustomer
                                    .computeIfAbsent(jb.getName().toLowerCase(), k -> new ArrayList<>())
                                    .add(jb);
                        }
                    }
                }
            }

            int rowIdx = 1;
            plSheet.createRow(rowIdx++).createCell(0);
            plSheet.getRow(rowIdx-1).getCell(0).setCellValue("Total Sales");
            plSheet.getRow(rowIdx-1).createCell(1).setCellValue(sales);

            plSheet.createRow(rowIdx++).createCell(0);
            plSheet.getRow(rowIdx-1).getCell(0).setCellValue("Indirect Income");
            plSheet.getRow(rowIdx-1).createCell(1).setCellValue(indirectIncome);

            plSheet.createRow(rowIdx++).createCell(0);
            plSheet.getRow(rowIdx-1).getCell(0).setCellValue("Purchases");
            plSheet.getRow(rowIdx-1).createCell(1).setCellValue(purchasesSum);

            plSheet.createRow(rowIdx++).createCell(0);
            plSheet.getRow(rowIdx-1).getCell(0).setCellValue("Expenses");
            plSheet.getRow(rowIdx-1).createCell(1).setCellValue(expenses);

            plSheet.createRow(rowIdx++).createCell(0);
            plSheet.getRow(rowIdx-1).getCell(0).setCellValue("Net Profit");
            plSheet.getRow(rowIdx-1).createCell(1).setCellValue(sales + indirectIncome - expenses - purchasesSum);

            for (int i = 0; i < 2; i++) {
                plSheet.autoSizeColumn(i);
            }

            // Sheet 2: Customer Outstanding
            Sheet outSheet = workbook.createSheet("Customer Outstanding");
            Row outHeader = outSheet.createRow(0);
            outHeader.createCell(0).setCellValue("Customer Name");
            outHeader.createCell(1).setCellValue("Vehicle Number");
            outHeader.createCell(2).setCellValue("Mobile Number");
            outHeader.createCell(3).setCellValue("Outstanding Amount");
            outHeader.createCell(4).setCellValue("Last Payment Date");
            outHeader.createCell(5).setCellValue("Credit Limit");
            outHeader.createCell(6).setCellValue("Status");

            List<customer> customers = new ArrayList<>();
            for (String uid : uids) {
                customers.addAll(CustomerRepository.findByUserId(uid));
            }
            Map<String, customer> customerMap = new HashMap<>();
            for (customer c : customers) {
                if (c.getName() != null) customerMap.put(c.getName().toLowerCase(), c);
            }

            int outIdx = 1;
            for (customer co : customerMap.values()) {
                double totalB = 0;
                double totalJ = 0;
                String lastPayDate = "";
                String vNum = co.getVehicleNumber();

                List<jamabaki> customerEntries = co.getName() != null
                        ? jamabakiByCustomer.getOrDefault(co.getName().toLowerCase(), Collections.emptyList())
                        : Collections.emptyList();
                for (jamabaki jb : customerEntries) {
                    totalB += jb.getBaki();
                    totalJ += jb.getJama();
                    if (jb.getJama() > 0) {
                        if (lastPayDate.isEmpty() || (jb.getDate() != null && jb.getDate().compareTo(lastPayDate) > 0)) {
                            lastPayDate = jb.getDate();
                        }
                    }
                    if (jb.getBakiNote() != null && !jb.getBakiNote().isEmpty()) {
                        vNum = jb.getBakiNote();
                    }
                }

                double outstanding = totalB - totalJ;
                Row r = outSheet.createRow(outIdx++);
                r.createCell(0).setCellValue(co.getName() != null ? co.getName() : "");
                r.createCell(1).setCellValue(vNum != null ? vNum : "");
                r.createCell(2).setCellValue(co.getPhone() != null ? co.getPhone() : "");
                r.createCell(3).setCellValue(outstanding);
                r.createCell(4).setCellValue(lastPayDate);
                r.createCell(5).setCellValue(co.getCreditLimit() != null ? co.getCreditLimit() : 0.0);
                r.createCell(6).setCellValue(co.getStatus() != null ? co.getStatus() : (outstanding > 0 ? "Unpaid" : "Paid"));
            }

            // Sheet 3: Indirect Income
            Sheet incSheet = workbook.createSheet("Indirect Income");
            Row incHeader = incSheet.createRow(0);
            incHeader.createCell(0).setCellValue("Income Type");
            incHeader.createCell(1).setCellValue("Amount");
            incHeader.createCell(2).setCellValue("Date");
            incHeader.createCell(3).setCellValue("Description");

            int incIdx = 1;
            for (jamabaki jb : indirectIncomeRows) {
                Row r = incSheet.createRow(incIdx++);
                r.createCell(0).setCellValue(jb.getBakiNote() != null ? jb.getBakiNote() : "");
                r.createCell(1).setCellValue(jb.getJama());
                r.createCell(2).setCellValue(jb.getDate() != null ? jb.getDate() : "");
                r.createCell(3).setCellValue(jb.getJamaNote() != null ? jb.getJamaNote() : "");
            }

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            workbook.write(bos);

            Long displayPumpId = (pumpId != null) ? pumpId : (caller.getPumpId() != null ? caller.getPumpId() : 0L);
            String filename = "Pump" + displayPumpId + "_Financial_Report_" + startDate.substring(0, 4) + ".xlsx";

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
            headers.setContentDisposition(ContentDisposition.builder("attachment").filename(filename).build());

            return ResponseEntity.ok().headers(headers).body(bos.toByteArray());
        } catch (IOException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    @GetMapping("/export/csv")
    public ResponseEntity<byte[]> exportCsv(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam String startDate,
            @RequestParam String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);

        double sales = 0, expenses = 0, purchases = 0, indirectIncome = 0;
        for (String uid : uids) {
            sales += getSalesForUser(uid, startDate, endDate);
            expenses += getExpensesForUser(uid, startDate, endDate);
            purchases += getPurchasesForUser(uid, startDate, endDate);

            List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
            for (jamabaki jb : jbList) {
                if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                    if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                        indirectIncome += jb.getJama();
                    }
                }
            }
        }

        StringBuilder csv = new StringBuilder();
        csv.append("Financial Report Summary\n");
        csv.append("Date Range,").append(startDate).append(" to ").append(endDate).append("\n\n");
        csv.append("Particular,Amount (INR)\n");
        csv.append("Total Sales,").append(sales).append("\n");
        csv.append("Indirect Income,").append(indirectIncome).append("\n");
        csv.append("Total Purchases,").append(purchases).append("\n");
        csv.append("Total Expenses,").append(expenses).append("\n");
        csv.append("Net Profit,").append(sales + indirectIncome - expenses - purchases).append("\n");

        byte[] csvBytes = csv.toString().getBytes();
        Long displayPumpId = (pumpId != null) ? pumpId : (caller.getPumpId() != null ? caller.getPumpId() : 0L);
        String filename = "Pump" + displayPumpId + "_Financial_Report_" + startDate.substring(0, 4) + ".csv";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("text/csv"));
        headers.setContentDisposition(ContentDisposition.builder("attachment").filename(filename).build());

        return ResponseEntity.ok().headers(headers).body(csvBytes);
    }

    @GetMapping("/export/pdf")
    public ResponseEntity<byte[]> exportPdf(
            @RequestParam String userId,
            @RequestParam(required = false) Long pumpId,
            @RequestParam String startDate,
            @RequestParam String endDate) {
        DAOUser caller = validateUserAndGet(userId);
        if (caller == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        List<String> uids = getUserIdsForPump(caller, pumpId);

        double sales = 0, expenses = 0, purchases = 0, indirectIncome = 0;
        for (String uid : uids) {
            sales += getSalesForUser(uid, startDate, endDate);
            expenses += getExpensesForUser(uid, startDate, endDate);
            purchases += getPurchasesForUser(uid, startDate, endDate);

            List<jamabaki> jbList = JamabakiRepository.findByUserId(uid);
            for (jamabaki jb : jbList) {
                if ("INDIRECT_INCOME".equalsIgnoreCase(jb.getType())) {
                    if (jb.getDate() != null && jb.getDate().compareTo(startDate) >= 0 && jb.getDate().compareTo(endDate) <= 0) {
                        indirectIncome += jb.getJama();
                    }
                }
            }
        }

        double profit = sales + indirectIncome - expenses - purchases;

        try {
            Context ctx = new Context();
            ctx.setVariable("startDate", startDate);
            ctx.setVariable("endDate", endDate);
            ctx.setVariable("sales", sales);
            ctx.setVariable("expenses", expenses);
            ctx.setVariable("purchases", purchases);
            ctx.setVariable("indirectIncome", indirectIncome);
            ctx.setVariable("profit", profit);
            Long displayPumpId = (pumpId != null) ? pumpId : (caller.getPumpId() != null ? caller.getPumpId() : 0L);
            ctx.setVariable("pumpId", displayPumpId);

            String html = SHARED_TEMPLATE_ENGINE.process("ItReturn", ctx);

            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            ITextRenderer renderer = new ITextRenderer();
            renderer.setDocumentFromString(html);
            renderer.layout();
            renderer.createPDF(outputStream);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDisposition(ContentDisposition.builder("attachment").filename("Profit_Loss_Report.pdf").build());

            return ResponseEntity.ok().headers(headers).body(outputStream.toByteArray());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }
}
