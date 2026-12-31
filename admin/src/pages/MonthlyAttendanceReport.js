import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import {
  Alert, Autocomplete, Box, Button, MenuItem, Stack, Table, TableBody, TableCell,
  Dialog, DialogTitle, DialogContent, DialogActions,
  TableContainer, TableHead, TableRow, TextField, Typography,
} from "@mui/material";
import DownloadIcon from "@mui/icons-material/Download";
import * as XLSX from "xlsx-js-style";
import { API_BASE_URL, fetchWithTimeout } from "../config/api";

const columns = [
  ["rank", "Rank"], ["name", "Employee"], ["branch", "Branch"],
  ["present", "Present"], ["absent", "Absent"],
  ["scheduled", "Scheduled week-offs"], ["used", "Used week-offs (completed dates)"],
  ["holidays", "Holiday"], ["cl", "Approved CL"],
  ["lateDays", "Late days"], ["late", "Actual late (min)"], ["earlyDays", "Early out days"],
  ["early", "Early out (min)"], ["missed", "Missed Clockouts"], ["lop", "LOP"],
];
const displayColumns = columns.filter(([key]) => !["late", "used", "early"].includes(key))
  .map(([key, label]) => [key, ({
    lateDays: "Late", scheduled: "Week Off",
    earlyDays: "Early Clock out",
  })[key] || label]);

function duration(days, minutes) {
  if (days == null || minutes == null) return "-";
  return `${days} ${days === 1 ? "day" : "days"} / ${minutes} min`;
}

const todayInIndia = () => new Intl.DateTimeFormat("en-CA", {
  timeZone: "Asia/Kolkata", year: "numeric", month: "2-digit", day: "2-digit",
}).format(new Date());
const present = (value) => value != null && value !== "" && value !== "-";
const formatTime = (value) => {
  if (!present(value)) return "-";
  const text = String(value).trim();
  const timeMatch = text.match(/(?:T|\s|^)(\d{2}):(\d{2})(?::\d{2})?/);
  if (timeMatch && !/(Z|[+-]\d{2}:?\d{2})$/i.test(text)) {
    const hour24 = Number(timeMatch[1]);
    const minute = timeMatch[2];
    const period = hour24 >= 12 ? "PM" : "AM";
    const hour12 = hour24 % 12 || 12;
    return `${String(hour12).padStart(2, "0")}:${minute} ${period}`;
  }
  const parsed = new Date(text);
  if (!Number.isNaN(parsed.getTime())) {
    return new Intl.DateTimeFormat("en-IN", {
      timeZone: "Asia/Kolkata", hour: "2-digit", minute: "2-digit", hour12: true,
    }).format(parsed);
  }
  return text;
};
let checkedInitialNavigation = false;
const dateKey = (value) => {
  const date = String(value || "").slice(0, 10);
  return /^\d{2}\/\d{2}\/\d{4}$/.test(date) ? date.split("/").reverse().join("-") : date;
};
async function get(path, params) {
  const response = await fetchWithTimeout(`${API_BASE_URL}/api/${path}?${params}`);
  if (!response.ok) throw new Error(`Request failed (HTTP ${response.status})`);
  return response.json();
}

function summarize(employee, records, payroll, today) {
  const byDate = new Map();
  for (const row of records) {
    const date = dateKey(row.date);
    if (!date || date > today) continue;
    const rows = byDate.get(date) || [];
    rows.push(row);
    byDate.set(date, rows);
  }
  const unique = [...byDate.values()].filter((rows) => rows.length === 1).map(([row]) => row);
  const duplicate = unique.length !== byDate.size;
  const missed = unique.filter((row) => present(row.timeIn) && !present(row.timeOut));
  const late = unique.map((row) => Math.max(0, Number(row.lateMinutes) || 0));
  const early = unique.map((row) => Math.max(0, Number(row.earlyOutMinutes) || 0));
  const calendarRows = payroll?.dailyRows ?? [...new Map(
    records.filter((row) => dateKey(row.date)).map((row) => [dateKey(row.date), row])
  ).values()];
  const days = calendarRows.filter((row) => dateKey(row.date) <= today);
  const holidayWeekOffs = payroll?.dailyRows?.filter((row) => row.weekOff && row.holiday).length;
  const paidLeaveDates = new Set(
    (payroll?.dailyRows || [])
      .filter((row) => row.paidPayrollDay && (/leave/i.test(String(row.payrollRemark || ""))
        || (row.countStatus === "Absent" && !row.weekOff && !row.holiday)))
      .map((row) => dateKey(row.date))
  );
  const absentRows = unique.filter((row) => row.countStatus === "Absent"
    && !row.weekOff && !row.holiday && !present(row.timeIn) && !present(row.timeOut)
    && !paidLeaveDates.has(dateKey(row.date)));
  const absentCount = duplicate ? null : absentRows.length;
  return {
    autoLop: payroll?.absentDays ?? absentCount,
    details: {
      name: unique,
      present: unique.filter((row) => row.countStatus === "Present"),
      absent: absentRows,
      scheduled: calendarRows.filter((row) => row.weekOff && !row.holiday),
      holidays: calendarRows.filter((row) => row.holiday),
      lateDays: unique.filter((row) => row.lateMinutes > 0),
      earlyDays: unique.filter((row) => row.earlyOutMinutes > 0),
      missed,
    },
    id: employee.id, branch: employee.branch || "",
    presentDays: duplicate ? null : unique.filter((row) => row.countStatus === "Present").length,
    absent: absentCount,
    name: [employee.firstName, employee.lastName].filter(Boolean).join(" "),
    lateDays: duplicate ? null : late.filter(Boolean).length,
    late: duplicate ? null : late.reduce((a, b) => a + b, 0),
    earlyDays: duplicate ? null : early.filter(Boolean).length,
    early: duplicate ? null : early.reduce((a, b) => a + b, 0),
    missed: duplicate ? null : missed.length,
    scheduled: payroll?.weekOffDays == null
      ? (calendarRows.length ? calendarRows.filter((row) => row.weekOff && !row.holiday).length : null)
      : Math.max(0, payroll.weekOffDays - (holidayWeekOffs ?? 0)),
    used: calendarRows.length ? days.filter((row) => row.weekOff && !row.holiday && !present(row.timeIn) && !present(row.timeOut)).length : null,
    cl: payroll?.paidCasualDays,
    holidays: payroll?.holidayDaysTotal ?? (calendarRows.length ? calendarRows.filter((row) => row.holiday).length : null),
  };
}

export default function MonthlyAttendanceReport() {
  const [params, setParams] = useSearchParams();
  useEffect(() => {
    if (checkedInitialNavigation) return;
    checkedInitialNavigation = true;
    const navigation = window.performance.getEntriesByType("navigation")[0];
    const initialPath = navigation ? new URL(navigation.name).pathname : "";
    if (navigation?.type === "reload" && /\/report\/?$/i.test(initialPath)) {
      setParams((previous) => {
        const next = new URLSearchParams(previous);
        ["period", "branch", "employee"].forEach((key) => next.delete(key));
        return next;
      }, { replace: true });
    }
  }, [setParams]);
  const month = params.get("period") || todayInIndia().slice(0, 7);
  const branch = params.get("branch") || "";
  const search = params.get("employee") || "";
  const [result, setResult] = useState(null);
  const reportCache = useRef(new Map());
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  const [lopDrafts, setLopDrafts] = useState({});
  const [savedLop, setSavedLop] = useState(() => {
    try { return JSON.parse(localStorage.getItem("monthly-report-lop") || "{}") || {}; }
    catch { return {}; }
  });
  const [lopError, setLopError] = useState("");
  const [detail, setDetail] = useState(null);
  async function openDetail(row, key, label) {
    const selection = { name: row.name, key, label, rows: row.details?.[key] || [], loading: key === "cl" };
    setDetail(selection);
    if (key !== "cl") return;
    try {
      const leaves = await get("leaves/all", new URLSearchParams({ clientId: active.clientId }));
      const start = `${active.month}-01`;
      const end = `${active.month}-${calendarDays}`;
      const rows = leaves.filter((leave) => {
        const from = dateKey(leave.startDate || leave.date);
        const to = dateKey(leave.endDate) || from;
        return String(leave.employeeId ?? leave.employee?.id) === String(row.id)
          && /^approved$/i.test(leave.status) && /^(casual leave|cl)$/i.test(leave.leaveType)
          && from && from <= end && to >= start;
      });
      setDetail((current) => current === selection ? { ...selection, rows, loading: false } : current);
    } catch {
      setDetail((current) => current === selection
        ? { ...selection, loading: false, error: "Could not load approved leave details." } : current);
    }
  }
  const [directory, setDirectory] = useState([]);
  const [branchError, setBranchError] = useState("");
  useEffect(() => {
    let active = true;
    async function loadBranches() {
      try {
        const clientId = JSON.parse(localStorage.getItem("loggedInClient") || "{}")?.id;
        if (!clientId) throw new Error("Sign in again to load branches.");
        const employees = await get("payroll/employees", new URLSearchParams({ clientId }));
        if (active) setDirectory(employees.map((employee) => ({
          ...employee, name: [employee.firstName, employee.lastName].filter(Boolean).join(" "),
        })));
      } catch {
        if (active) setBranchError("Could not load branches.");
      }
    }
    loadBranches();
    return () => { active = false; };
  }, []);
  const [year, monthNumber] = month.split("-");
  const active = result;
  const lopKey = (row) => `${active.clientId}:${active.month}:${row.id}`;
  const calendarDays = active ? new Date(Number(active.month.slice(0, 4)), Number(active.month.slice(5)), 0).getDate() : 0;
  function saveLop(row) {
    const key = lopKey(row);
    const value = lopDrafts[key];
    if (value == null || value.trim() === "" || !Number.isFinite(Number(value))
      || Number(value) < 0 || Number(value) > calendarDays) {
      setLopError(`Enter LOP days between 0 and ${calendarDays}.`);
      return;
    }
    const next = { ...savedLop, [key]: Number(value) };
    try {
      localStorage.setItem("monthly-report-lop", JSON.stringify(next));
      setSavedLop(next);
      setLopError("");
    } catch {
      setLopError("Could not save LOP in this browser.");
    }
  }
  const branches = [...new Set(directory.map((employee) => employee.branch).filter(Boolean))].sort();
  const employeeOptions = directory.filter((employee) => !branch || employee.branch === branch);
  const rows = (active?.rows || []).filter((row) => (!branch || row.branch === branch)
    && (!search || String(row.id) === search));
  const update = (key, value) => setParams((previous) => {
    const next = new URLSearchParams(previous);
    if (value) next.set(key, value); else next.delete(key);
    if (key === "branch") next.delete("employee");
    if (key === "period") {
      next.delete("branch");
      next.delete("employee");
    }
    return next;
  }, { replace: true });

  async function load(refresh = false) {
    if (loading) return;
    const cached = reportCache.current.get(month);
    if (cached && !refresh) {
      setError("");
      setResult(cached);
      return;
    }
    setLoading(true);
    setResult(null);
    setError("");
    try {
      const clientId = JSON.parse(localStorage.getItem("loggedInClient") || "{}")?.id;
      if (!clientId) throw new Error("Client session unavailable. Sign in again.");
      const today = todayInIndia();
      const employees = await get("payroll/employees", new URLSearchParams({ clientId }));
      const byEmployee = new Map();
      const limit = 1000;
      for (let page = 0; ; page += 1) {
        const records = await get("attendance-records/search", new URLSearchParams({
          clientId, month: Number(monthNumber), year, page, limit,
        }));
        for (const row of records) {
          const id = String(row.employeeId ?? row.employee?.id);
          if (!byEmployee.has(id)) byEmployee.set(id, []);
          byEmployee.get(id).push(row);
        }
        if (records.length < limit) break;
      }
      const summaries = employees.map((employee) =>
        summarize(employee, byEmployee.get(String(employee.id)) || [], null, today));
      summaries.sort((a, b) => (a.late ?? Infinity) - (b.late ?? Infinity)
        || (a.lateDays ?? Infinity) - (b.lateDays ?? Infinity) || a.name.localeCompare(b.name) || a.id - b.id);
      const report = { month, clientId, rows: summaries.map((row, index) => ({ ...row, rank: row.late == null ? null : index + 1 })) };
      setResult(report);
      const payrollById = new Map();
      for (let index = 0; index < employees.length; index += 8) {
        await Promise.all(employees.slice(index, index + 8).map(async (employee) => {
          const query = new URLSearchParams({ clientId, employeeId: employee.id, month: Number(monthNumber), year });
          const payroll = await get("payroll/month-payroll", query).catch(() => null);
          payrollById.set(employee.id, summarize(employee, byEmployee.get(String(employee.id)) || [], payroll, today));
        }));
        setResult({ ...report, rows: report.rows.map((row) => ({ ...row, ...payrollById.get(row.id) })) });
      }
      reportCache.current.set(month, { ...report, rows: report.rows.map((row) => ({ ...row, ...payrollById.get(row.id) })) });
    } catch (failure) {
      setError(failure.message);
    } finally {
      setLoading(false);
    }
  }

  function exportExcel() {
    const sheet = XLSX.utils.aoa_to_sheet([
      columns.map(([, label]) => label),
      ...rows.map((row) => {
        const values = { ...row, present: row.presentDays == null ? null : `${row.presentDays}/${calendarDays}`,
          lop: savedLop[lopKey(row)] ?? row.autoLop ?? null };
        return columns.map(([key]) => values[key] ?? null);
      }),
    ]);
    sheet["!cols"] = columns.map(([, label]) => ({ wch: Math.max(13, label.length + 3) }));
    sheet["!autofilter"] = { ref: sheet["!ref"] };
    const book = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(book, sheet, "Monthly Summary");
    XLSX.writeFile(book, `attendance-${active.month}.xlsx`);
  }

  return (
    <Box sx={{ p: { xs: 2, md: 3 }, minWidth: 0 }}>
      <Typography variant="h5" component="h1" sx={{
        mb: 2, px: 2, py: 1.5, borderRadius: 2, bgcolor: "#351153", color: "#fff",
      }}>Monthly Attendance Report</Typography>
      <Stack direction="row" useFlexGap flexWrap="wrap" spacing={2} sx={{ mb: 2 }}>
        <TextField id="report-period" size="small" type="month" label="Month & year" value={month} required disabled={loading}
          slotProps={{ inputLabel: { shrink: true }, htmlInput: { max: todayInIndia().slice(0, 7) } }}
          onChange={(event) => update("period", event.target.value)} />
        <TextField id="report-branch" select size="small" label="Branch" value={branch} sx={{ minWidth: 180 }}
          slotProps={{ inputLabel: { shrink: true }, select: { displayEmpty: true } }}
          error={Boolean(branchError)} helperText={branchError}
          onChange={(event) => update("branch", event.target.value)}>
          <MenuItem value="">All branches</MenuItem>
          {[...new Set([branch, ...branches, ...(active?.rows || []).map((row) => row.branch)].filter(Boolean))].sort()
            .map((value) => <MenuItem value={value} key={value}>{value}</MenuItem>)}
        </TextField>
        <Autocomplete id="report-employee-search" size="small" options={employeeOptions}
          sx={{ width: { xs: "100%", sm: 240 } }}
          value={employeeOptions.find((employee) => String(employee.id) === search) || null}
          getOptionLabel={(employee) => `${employee.name || "Employee"} (${employee.id})`}
          isOptionEqualToValue={(option, value) => option.id === value.id}
          onChange={(_, employee) => update("employee", employee ? String(employee.id) : "")}
          renderInput={(props) => <TextField {...props} label="Choose employee" placeholder="All employees" />} />
        <Button variant="contained" onClick={() => load()} disabled={loading}
          sx={{ bgcolor: "#351153", color: "#fff", "&:hover": { bgcolor: "#2a0d43" } }}>
          View Report
        </Button>
        {active?.month === month && <Button onClick={() => load(true)} disabled={loading}>Refresh</Button>}
        <Button startIcon={<DownloadIcon />} onClick={exportExcel} disabled={loading || !rows.length}>Export Excel</Button>
      </Stack>
      {loading && <Typography role="status">{active ? "Loading week-off, holiday and CL totals..." : "Loading ranked employees..."}</Typography>}
      {active && <Typography sx={{ mb: 1 }}>Report month: {active.month}</Typography>}
      {error && <Alert severity="error">{error}</Alert>}
      {lopError && <Alert severity="error">{lopError}</Alert>}
      {active && !rows.length && <Typography>No matching employees.</Typography>}
      {rows.length > 0 && (
        <TableContainer sx={{ maxHeight: "68vh", border: 1, borderColor: "divider", borderRadius: 2 }}>
          <Table stickyHeader size="small" aria-label="Monthly attendance summary">
            <TableHead><TableRow>{displayColumns.map(([key, label]) => (
              <TableCell key={key} sx={{ whiteSpace: "nowrap", fontWeight: 700,
                bgcolor: "#351153", color: "#fff" }}>{label}</TableCell>
            ))}</TableRow></TableHead>
            <TableBody>{rows.map((row) => (
              <TableRow hover key={row.id}>{displayColumns.map(([key, label]) => (
                <TableCell key={key} sx={{ whiteSpace: "nowrap", py: 1.25,
                  fontVariantNumeric: "tabular-nums" }}>
                  {key in (row.details || {}) || key === "cl" ? (
                    <Button size="small" sx={{ textTransform: "none", justifyContent: "flex-start" }}
                      aria-label={`${label} details for ${row.name}`} onClick={() => openDetail(row, key, label)}>
                      {key === "lateDays" ? duration(row.lateDays, row.late)
                        : key === "earlyDays" ? duration(row.earlyDays, row.early)
                        : key === "scheduled" ? (row.used == null || row.scheduled == null ? "-" : `${row.used}/${row.scheduled}`)
                        : key === "present" ? (row.presentDays == null ? "-" : `${row.presentDays}/${calendarDays}`)
                        : row[key] ?? "-"}
                    </Button>
                  )
                    : key === "lop" ? (
                      <Stack direction="row" spacing={1} alignItems="center">
                        <TextField size="small" type="number" sx={{ width: 85 }}
                          slotProps={{ htmlInput: { min: 0, max: calendarDays, step: "any", "aria-label": `LOP days for ${row.name}` } }}
                          value={lopDrafts[lopKey(row)] ?? savedLop[lopKey(row)] ?? row.autoLop ?? ""}
                          onChange={(event) => setLopDrafts((previous) => ({ ...previous, [lopKey(row)]: event.target.value }))} />
                        <Button size="small" variant="outlined" onClick={() => saveLop(row)}
                          disabled={lopDrafts[lopKey(row)] == null ||
                            (savedLop[lopKey(row)] != null && String(savedLop[lopKey(row)]) === lopDrafts[lopKey(row)])}>
                          {savedLop[lopKey(row)] != null && String(savedLop[lopKey(row)]) === (lopDrafts[lopKey(row)] ?? String(savedLop[lopKey(row)])) ? "Saved" : "Save"}
                        </Button>
                      </Stack>
                    )
                    : row[key] ?? "-"}
                </TableCell>
              ))}</TableRow>
            ))}</TableBody>
          </Table>
        </TableContainer>
      )}
      <Dialog open={Boolean(detail)} onClose={() => setDetail(null)} fullWidth maxWidth="md"
        aria-labelledby="report-detail-title">
        <DialogTitle id="report-detail-title">{detail?.name} | {detail?.label} | {active?.month}</DialogTitle>
        <DialogContent dividers>
          {detail?.loading ? <Typography role="status">Loading approved leave...</Typography>
            : detail?.error ? <Alert severity="error">{detail.error}</Alert>
            : !detail?.rows.length ? <Typography>No matching records.</Typography>
            : <TableContainer><Table size="small">
              <TableHead><TableRow>{(detail.key === "cl"
                ? ["Start", "End", "Leave type", "Status", "Reason"]
                : ["Date", "Status", "Time in", "Time out", "Late (min)", "Early out (min)"])
                .map((label) => <TableCell key={label}>{label}</TableCell>)}</TableRow></TableHead>
              <TableBody>{detail.rows.map((row, index) => (
                <TableRow key={row.id ?? index}>{(detail.key === "cl"
                  ? [row.startDate || row.date, row.endDate || row.startDate || row.date, row.leaveType, row.status, row.reason]
                  : [row.date, row.displayStatus || row.countStatus, formatTime(row.timeIn), formatTime(row.timeOut), row.lateMinutes, row.earlyOutMinutes])
                  .map((value, cell) => <TableCell key={cell}>{value ?? "-"}</TableCell>)}</TableRow>
              ))}</TableBody>
            </Table></TableContainer>}
        </DialogContent>
        <DialogActions><Button onClick={() => setDetail(null)}>Close</Button></DialogActions>
      </Dialog>
    </Box>
  );
}
