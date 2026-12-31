package com.forgeflow.mes.printing;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Writer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses allocation records without resolving order identity or production status. */
@Component
public class PrintingAllocationParser {
    private static final int MAX_ROWS = 12000;
    private static final int MAX_FILE_BYTES = 20 * 1024 * 1024;
    private static final String DESIGN = "(?:[0-9]{6}[A-Z][0-9]{2,3}|[A-Z][0-9]{2}-[0-9]{4}|B[0-9]{5}[A-Z]?)";
    private static final Pattern DESIGN_TOKEN = Pattern.compile(
            "(?i)(?<![A-Z0-9])((?:补坏网\\s*[:：]\\s*|补印|补做|补)?)((?:" + DESIGN + "))(?![0-9])");
    private static final Pattern FOLLOWING_DESIGN = Pattern.compile("(?:续订|续单|续)\\s*[-—：:]?\\s*$");
    private static final Pattern RENEWAL_TRAILER = Pattern.compile("^\\s*[-—]?\\s*(?:续订|续单|续)");
    private static final Pattern RENEWAL = Pattern.compile("(?i)(?:续订|续单|续)\\s*[-—：:]?\\s*([0-9]{6}(?:[A-Z][0-9]{0,3})?)|"
            + "([0-9]{6}(?:[A-Z][0-9]{0,3})?)\\s*[-—]?\\s*(?:续订|续单|续)");
    private static final Pattern TRANSFER = Pattern.compile("([\\p{IsHan}]{1,4}?)转([\\p{IsHan}]{1,4}?)(?=全部|重做|再做|补印|[\\s()（）,，;；—-]|$)");
    private static final Pattern VERSION = Pattern.compile("(?i)(?:^|[-—(（\\s]|上件|下件|小件|续订)([A-D]{1,4}[0-9]{0,2})(?=$|[-—)）/\\s,，])");
    private static final Pattern PART = Pattern.compile("上件|下件|小件");
    private static final Pattern POSITION = Pattern.compile("(?:指定位置|印刷位置|位置|部位)\\s*[:：]\\s*([^/，,；;()（）]+)");
    private static final Pattern POSITION_ANNOTATION = Pattern.compile("(?:^|[（(—-])\\s*"
            + "(边线|外框|瞳孔|眼白|眼睛高光|耳朵阴影|男女嘴唇上高光|原本上色区域)\\s*(?=$|[）)—-])");
    private static final Pattern BATCH = Pattern.compile("(?:生产批次|印刷批次|批次)\\s*[:：]\\s*([A-Za-z0-9_-]{1,40})(?=$|\\s|[,，;；()（）])");
    private static final String DATE = "(?:[0-9]{4}\\s*[-/.年]\\s*)?[0-9]{1,2}\\s*[-/.月]\\s*[0-9]{1,2}日?";
    private static final String NAME = "(?:[\\p{IsHan}]{1,12}|[A-Za-z][A-Za-z.'-]{0,23})";
    private static final Pattern ALLOCATION_LINE = Pattern.compile("^\\s*(" + NAME + ")\\s*(" + DATE + ")(?:\\s+|$)(.*)$");
    private static final Pattern DATE_VALUE = Pattern.compile("^(?:(\\d{4})\\s*[-/.年]\\s*)?(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})日?$");
    private static final Pattern NAME_VALUE = Pattern.compile("^" + NAME + "$");
    private static final Pattern COLOR = Pattern.compile("(?iu)(?:PANTONE\\s+)?(?:"
            + "(?:BLACK|WHITE|COOL\\s+GRAY|WARM\\s+GRAY)(?:\\s+[0-9]{1,2})?(?:\\s*[CU])?"
            + "|[0-9]{3,4}(?:\\s*[CU])?|(?:冷|暖)(?:灰)?\\s*[0-9]{1,2}"
            + "|[红橙黄绿青蓝紫粉黑白灰棕褐银金米肉肤彩浅深亮暗天湖墨朱玫瑰乳荧光]"
            + "(?:[红橙黄绿青蓝紫粉黑白灰棕褐银金米肉肤彩浅深亮暗天湖墨朱玫瑰乳荧光]{0,5})(?:色|夜光)?"
            + "|夜光|荧光|透明(?:色)?)(?:\\s+[0-9]{1,3}\\s*[%％])?");
    private static final Pattern COMPLETE_COLOR = Pattern.compile("^" + COLOR.pattern() + "$", COLOR.flags());
    private static final Pattern EXPLICIT_COLOR = Pattern.compile("(?:色号|颜色|潘通)\\s*[:：]\\s*(.+)");
    private static final Pattern UNKNOWN_COLOR = Pattern.compile("^(?:未知|待定|待补|待确认|未确定|暂无|无|没有|同原版|原样|不详)$");

    public static final class Row {
        public String raw, designNo, notes, sourceDate, sourceDateRaw, personName, relatedDesignNo;
        public String productVersion, part, position, type, sourceLocation, reviewReason;
        public String transferFrom, transferTo, batch;
        public boolean directBulk;
        public List<String> colors = new ArrayList<>();
    }

    public List<Row> parse(String filename, byte[] bytes) throws IOException {
        if (filename == null || bytes == null || bytes.length == 0 || bytes.length > MAX_FILE_BYTES) {
            throw new IOException("请选择 20 MB 以内的 Excel 或 PDF 文件");
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        List<Row> rows = new ArrayList<>();
        try {
            if (lower.endsWith(".pdf")) {
                parsePdf(bytes, rows);
            } else if (lower.endsWith(".xls") || lower.endsWith(".xlsx")) {
                parseWorkbook(bytes, rows);
            } else {
                throw new IOException("支持 .xls、.xlsx 和 .pdf 格式");
            }
        } catch (RuntimeException e) {
            throw new IOException("无法读取分配文件，请核对文件格式及内容", e);
        }
        if (rows.isEmpty()) throw new IOException("文件中没有可导入的记录");
        return rows;
    }

    private static void parsePdf(byte[] bytes, List<Row> rows) throws IOException {
        try (PDDocument document = PDDocument.load(bytes)) {
            if (document.getNumberOfPages() > 50) throw new IOException("PDF 最多支持 50 页");
            PositionedPdfText text = new PositionedPdfText();
            text.writeText(document, new Writer() {
                @Override public void write(char[] cbuf, int off, int len) { }
                @Override public void flush() { }
                @Override public void close() { }
            });
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                List<String> lines = text.pages.getOrDefault(page, Collections.emptyList());
                String pageLocation = "PDF 第" + page + "页";
                if (lines.isEmpty()) {
                    Row row = new Row();
                    row.raw = "";
                    row.sourceLocation = pageLocation;
                    row.reviewReason = "该页没有可提取的文字，请提交原始 Excel 或人工核对原页";
                    add(rows, row);
                }
                for (int line = 0; line < lines.size(); line++) {
                    String raw = lines.get(line);
                    if (!isTableHeading(raw)) parseLine(raw, pageLocation + " 第" + (line + 1) + "行", rows);
                }
            }
        }
    }

    private static final class PositionedPdfText extends PDFTextStripper {
        final Map<Integer, List<String>> pages = new HashMap<>();
        final List<TextPosition> glyphs = new ArrayList<>();
        boolean limitExceeded;

        PositionedPdfText() throws IOException { }

        @Override protected void processTextPosition(TextPosition point) {
            if (glyphs.size() < 200000) glyphs.add(point);
            else limitExceeded = true;
        }

        @Override protected void writePage() throws IOException {
            if (limitExceeded) throw new IOException("PDF 单页文字过多");
            glyphs.sort(Comparator.comparingDouble(TextPosition::getYDirAdj));
            List<String> lines = new ArrayList<>();
            List<TextPosition> line = new ArrayList<>();
            float baseline = 0;
            for (TextPosition point : glyphs) {
                if (!line.isEmpty() && point.getYDirAdj() - baseline > 4.25f) {
                    appendLine(lines, line);
                    line.clear();
                }
                if (line.isEmpty()) baseline = point.getYDirAdj();
                line.add(point);
            }
            appendLine(lines, line);
            pages.put(getCurrentPageNo(), lines);
            glyphs.clear();
        }

        private void appendLine(List<String> lines, List<TextPosition> line) {
            line.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
            StringBuilder result = new StringBuilder();
            TextPosition previous = null;
            for (TextPosition point : line) {
                String unicode = point.getUnicode();
                if (unicode == null || unicode.isEmpty()) continue;
                if (previous != null) {
                    float gap = point.getXDirAdj() - previous.getXDirAdj() - previous.getWidthDirAdj();
                    if (Math.abs(point.getXDirAdj() - previous.getXDirAdj()) < .3f && unicode.equals(previous.getUnicode())) continue;
                    float space = Math.max(1.1f, Math.min(3f, point.getFontSizeInPt() * .16f));
                    if (gap > space && !Character.isWhitespace(result.charAt(result.length() - 1))) result.append(' ');
                }
                result.append(unicode);
                previous = point;
            }
            String normalized = cleanLine(result.toString());
            if (!normalized.isEmpty()) lines.add(normalized);
        }
    }

    private enum Column { PERSON, DATE, DESIGN, RAW, COLOR, NOTES, RELATED, VERSION, PART, POSITION, BATCH, TYPE }

    private static void parseWorkbook(byte[] bytes, List<Row> rows) throws IOException {
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            for (Sheet sheet : workbook) {
                Map<Column, Integer> columns = new EnumMap<>(Column.class);
                Map<Integer, List<CellRangeAddress>> verticalMerges = verticalMerges(sheet);
                for (org.apache.poi.ss.usermodel.Row physical : sheet) {
                    Map<Integer, String> cells = new HashMap<>();
                    int lastCell = physical.getLastCellNum();
                    for (Cell cell : physical) cells.put(cell.getColumnIndex(), cellText(cell, formatter));
                    for (Map.Entry<Integer, List<CellRangeAddress>> merge : verticalMerges.entrySet()) {
                        if (columns.get(Column.PERSON) != null && !merge.getKey().equals(columns.get(Column.PERSON))
                                && !merge.getKey().equals(columns.get(Column.DATE))) continue;
                        if (!cells.getOrDefault(merge.getKey(), "").isEmpty()) continue;
                        for (CellRangeAddress region : merge.getValue()) {
                            if (region.isInRange(physical.getRowNum(), merge.getKey())) {
                                org.apache.poi.ss.usermodel.Row top = sheet.getRow(region.getFirstRow());
                                cells.put(merge.getKey(), cellText(top == null ? null : top.getCell(merge.getKey()), formatter));
                                lastCell = Math.max(lastCell, merge.getKey() + 1);
                                break;
                            }
                        }
                    }
                    List<String> ordered = new ArrayList<>();
                    for (int column = 0; column < lastCell; column++) ordered.add(cells.getOrDefault(column, ""));
                    String raw = joinCells(ordered);
                    if (raw.isEmpty()) continue;
                    Map<Column, Integer> headings = headings(ordered);
                    if (!headings.isEmpty()) {
                        columns = headings;
                        continue;
                    }
                    String location = sheet.getSheetName() + " 第" + (physical.getRowNum() + 1) + "行";
                    if (columns.isEmpty()) parseLine(raw, location, rows);
                    else parseWorkbookRow(columns, cells, ordered, raw, location, rows);
                }
            }
        }
    }

    private static Map<Integer, List<CellRangeAddress>> verticalMerges(Sheet sheet) {
        Map<Integer, List<CellRangeAddress>> ranges = new HashMap<>();
        for (CellRangeAddress region : sheet.getMergedRegions()) {
            if (region.getFirstColumn() == region.getLastColumn()) {
                ranges.computeIfAbsent(region.getFirstColumn(), key -> new ArrayList<>()).add(region);
            }
        }
        return ranges;
    }

    private static String cellText(Cell cell, DataFormatter formatter) {
        if (cell == null) return "";
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            type = cell.getCachedFormulaResultType();
            if (type == CellType.STRING) return cell.getStringCellValue().trim();
            if (type != CellType.NUMERIC) return "[公式]";
        }
        if (type == CellType.NUMERIC) {
            if (DateUtil.isCellDateFormatted(cell)) {
                Date date = cell.getDateCellValue();
                if (date != null) return date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().toString();
            }
            if (cell.getCellType() == CellType.FORMULA) {
                return formatter.formatRawCellContents(cell.getNumericCellValue(), cell.getCellStyle().getDataFormat(), cell.getCellStyle().getDataFormatString()).trim();
            }
        }
        return formatter.formatCellValue(cell).trim();
    }

    private static Map<Column, Integer> headings(List<String> cells) {
        Map<Column, Integer> headings = new EnumMap<>(Column.class);
        for (int i = 0; i < cells.size(); i++) {
            Column column = heading(cells.get(i));
            if (column != null) headings.putIfAbsent(column, i);
        }
        if (!headings.containsKey(Column.PERSON) || !headings.containsKey(Column.DATE)) headings.clear();
        return headings;
    }

    private static Column heading(String text) {
        switch (text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT)) {
            case "人员": case "派送人员": case "分配人员": case "负责人": case "person": return Column.PERSON;
            case "日期": case "派送日期": case "分配日期": case "源日期": case "date": return Column.DATE;
            case "图号": case "产品图号": case "designno": return Column.DESIGN;
            case "记录": case "印刷记录": case "分配记录": case "图号及备注": case "内容": case "record": return Column.RAW;
            case "色号": case "印刷色号": case "颜色": case "潘通色号": case "color": return Column.COLOR;
            case "备注": case "特殊备注": case "生产备注": case "notes": return Column.NOTES;
            case "续订图号": case "关联图号": case "续订编号": return Column.RELATED;
            case "版本": case "产品版本": return Column.VERSION;
            case "部件": case "产品部件": return Column.PART;
            case "位置": case "部位": case "印刷位置": case "印刷部位": return Column.POSITION;
            case "批次": case "生产批次": return Column.BATCH;
            case "印刷类型": case "生产类型": return Column.TYPE;
            default: return null;
        }
    }

    private static void parseWorkbookRow(Map<Column, Integer> columns, Map<Integer, String> cells, List<String> ordered,
                                         String raw, String location, List<Row> rows) throws IOException {
        String person = cells.get(columns.get(Column.PERSON));
        String date = cells.get(columns.get(Column.DATE));
        List<String> records = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            if (!columns.containsValue(i) || Integer.valueOf(i).equals(columns.get(Column.RAW))
                    || Integer.valueOf(i).equals(columns.get(Column.DESIGN))) records.add(ordered.get(i));
        }
        String body = joinCells(records);
        List<Row> parsed = extractRecords(person, date, body, raw, location);
        String specifiedColors = cells.get(columns.get(Column.COLOR));
        String specifiedNotes = cells.get(columns.get(Column.NOTES));
        for (Row row : parsed) {
            row.raw = raw;
            if (parsed.size() == 1) {
                if (hasValue(specifiedNotes)) {
                    row.notes = joinNotes(row.notes, specifiedNotes);
                    applyQualifiers(row, specifiedNotes);
                }
                if (hasValue(specifiedColors)) applyColorList(row, specifiedColors, true);
                assignExplicit(row, Column.RELATED, cells.get(columns.get(Column.RELATED)));
                assignExplicit(row, Column.VERSION, cells.get(columns.get(Column.VERSION)));
                assignExplicit(row, Column.PART, cells.get(columns.get(Column.PART)));
                assignExplicit(row, Column.POSITION, cells.get(columns.get(Column.POSITION)));
                assignExplicit(row, Column.BATCH, cells.get(columns.get(Column.BATCH)));
                String type = cells.get(columns.get(Column.TYPE));
                if (hasValue(type)) {
                    applyQualifiers(row, type);
                    if (row.type == null && !type.matches("打样\\s*[/、和及+]\\s*大货")) review(row, "生产类型待确认");
                }
            } else if (hasValue(specifiedColors) || hasValue(specifiedNotes) || hasValue(cells.get(columns.get(Column.TYPE)))
                    || hasValue(cells.get(columns.get(Column.RELATED))) || hasValue(cells.get(columns.get(Column.VERSION)))
                    || hasValue(cells.get(columns.get(Column.PART))) || hasValue(cells.get(columns.get(Column.POSITION)))
                    || hasValue(cells.get(columns.get(Column.BATCH)))) {
                review(row, "同一表格行的多个图号共用独立字段，需确认其各自归属");
            }
            add(rows, row);
        }
    }

    private static void assignExplicit(Row row, Column column, String value) {
        if (!hasValue(value)) return;
        String existing;
        switch (column) {
            case RELATED: existing = row.relatedDesignNo; break;
            case VERSION: existing = row.productVersion; break;
            case PART: existing = row.part; break;
            case POSITION: existing = row.position; break;
            case BATCH: existing = row.batch; break;
            default: return;
        }
        if (existing != null && !existing.equalsIgnoreCase(value)) {
            review(row, "独立字段与图号备注内容不一致");
            return;
        }
        switch (column) {
            case RELATED: row.relatedDesignNo = value.toUpperCase(Locale.ROOT); break;
            case VERSION: row.productVersion = value; break;
            case PART: row.part = value; break;
            case POSITION: row.position = value; break;
            case BATCH: row.batch = value; break;
            default: break;
        }
    }

    private static void parseLine(String raw, String location, List<Row> rows) throws IOException {
        Matcher line = ALLOCATION_LINE.matcher(raw);
        String person = null;
        String date = null;
        String body = raw;
        if (line.matches()) {
            person = line.group(1);
            date = line.group(2);
            body = line.group(3);
        }
        for (Row row : extractRecords(person, date, body, raw, location)) add(rows, row);
    }

    private static List<Row> extractRecords(String person, String date, String body, String raw, String location) {
        List<Row> rows = new ArrayList<>();
        Matcher tokens = DESIGN_TOKEN.matcher(body);
        int start = -1;
        int designEnd = 0;
        int segmentEnd = 0;
        String designNo = null;
        String prefix = "";
        boolean sharedDesign = false;
        while (tokens.find()) {
            if (start >= 0 && tokens.group(1).isEmpty()) {
                String gap = body.substring(segmentEnd, tokens.start());
                if (FOLLOWING_DESIGN.matcher(gap).find()
                        || (gap.trim().matches("[-—]") && RENEWAL_TRAILER.matcher(body).region(tokens.end(), body.length()).find())) {
                    segmentEnd = tokens.end();
                    continue;
                }
                if (gap.trim().matches("[/／]")) {
                    sharedDesign = true;
                    segmentEnd = tokens.end();
                    continue;
                }
            }
            if (start >= 0) rows.add(parseRecord(person, date, body.substring(start, tokens.start()),
                    designNo, prefix, designEnd - start, location, sharedDesign));
            else if (hasValue(body.substring(0, tokens.start())) && !body.substring(0, tokens.start()).trim().matches("[-,，;；、|]+")) {
                Row fragment = makeRecord(person, date, body.substring(0, tokens.start()), location);
                review(fragment, "图号前有独立文字，需确认归属");
                rows.add(fragment);
            }
            start = tokens.start();
            designEnd = tokens.end();
            segmentEnd = designEnd;
            designNo = tokens.group(2).toUpperCase(Locale.ROOT);
            prefix = tokens.group(1);
            sharedDesign = false;
        }
        if (start >= 0) rows.add(parseRecord(person, date, body.substring(start), designNo, prefix, designEnd - start, location, sharedDesign));
        else {
            Row fragment = makeRecord(person, date, raw, location);
            review(fragment, "没有可确定的图号");
            rows.add(fragment);
        }
        return rows;
    }

    private static Row parseRecord(String person, String date, String record, String designNo, String prefix,
                                   int designEnd, String location, boolean sharedDesign) {
        Row row = makeRecord(person, date, record, location);
        row.designNo = designNo;
        String suffix = record.substring(designEnd).trim().replaceFirst("^[-—\\s:：]+", "").replaceFirst("[,，;；、|\\s]+$", "");
        if (sharedDesign) {
            row.notes = row.raw;
            review(row, "多个图号共享网版或备注，需确认对应关系");
            return row;
        }
        if (!prefix.isEmpty() || !suffix.isEmpty()) {
            if (!applyColorList(row, suffix, false) || !prefix.isEmpty()) row.notes = joinNotes(prefix, suffix);
            applyQualifiers(row, prefix + suffix);
            if (row.colors.isEmpty()) extractEmbeddedColors(row, suffix);
        }
        if (row.relatedDesignNo != null && !row.relatedDesignNo.matches("(?i)" + DESIGN)) review(row, "续订编号需匹配实际订单");
        return row;
    }

    private static Row makeRecord(String person, String date, String raw, String location) {
        Row row = new Row();
        row.raw = raw.trim();
        row.sourceLocation = location;
        if (hasValue(person) && NAME_VALUE.matcher(person).matches()) row.personName = person;
        else review(row, "派送人员待确认");
        row.sourceDateRaw = hasValue(date) ? date.trim() : null;
        row.sourceDate = normalizeDate(date);
        if (row.sourceDate == null) review(row, "来源日期待确认");
        return row;
    }

    private static void applyQualifiers(Row row, String value) {
        Matcher transfer = TRANSFER.matcher(value);
        if (transfer.find()) {
            row.transferFrom = transfer.group(1);
            row.transferTo = transfer.group(2);
            if (row.personName != null && !row.personName.equals(row.transferTo)) review(row, "派送人员与转交接收人不同");
        } else if (value.contains("转")) review(row, "转交人员待确认");
        Matcher renewal = RENEWAL.matcher(value);
        if (renewal.find()) {
            row.relatedDesignNo = (renewal.group(1) == null ? renewal.group(2) : renewal.group(1)).toUpperCase(Locale.ROOT);
            if (!row.relatedDesignNo.matches("(?i)" + DESIGN)) review(row, "续订编号需匹配实际订单");
        } else if (value.matches("(?s).*(?:续订|续单|初续|^续|[-—]续).*")) review(row, "续订关系待确认");
        Matcher version = VERSION.matcher(value);
        if (version.find()) row.productVersion = version.group(1).toUpperCase(Locale.ROOT);
        Matcher part = PART.matcher(value);
        if (part.find()) {
            row.part = part.group();
            if (part.find() && !row.part.equals(part.group())) review(row, "同一条记录涉及多个部件");
        }
        Matcher position = POSITION.matcher(value);
        if (position.find()) row.position = position.group(1).trim();
        else {
            Matcher annotation = POSITION_ANNOTATION.matcher(value);
            if (annotation.find()) row.position = annotation.group(1);
        }
        Matcher batch = BATCH.matcher(value);
        if (batch.find()) row.batch = batch.group(1);
        if (value.matches("(?s).*不打样[\\s,，—-]*直接大货.*")) {
            row.directBulk = true;
        } else if (value.contains("没打样") || value.contains("不打样")) {
            review(row, "打样要求待确认");
        }
        String type = null;
        if (value.matches("(?s).*(?:返工|重做|重新做|全部更新|全部改丝印).*")) type = "REWORK";
        else if (value.matches("(?s).*(?:补印|补做|漏做|加印|补坏网).*|^补.*")) type = "REPRINT";
        else if (value.trim().matches("打样|SAMPLE")) type = "SAMPLE";
        else if (value.trim().matches("大货|BULK")) type = "BULK";
        if (row.type != null && type != null && !row.type.equals(type)) review(row, "生产类型有冲突");
        else if (type != null) row.type = type;
        if (row.directBulk && row.type != null && !"BULK".equals(row.type)) review(row, "直接大货与其他生产类型待核对");
        if (value.contains("公共网版") || value.matches("(?s).*用(?:原来|初订|旧).*网版.*")) review(row, "沿用或公共网版需确认来源");
        if (value.matches("(?s).*?(?:几个色|[0-9一二两三四五六七八九十]+个色|网版损坏|网版坏了).*")) review(row, "网版或者色号要求待补充");
    }

    private static boolean applyColorList(Row row, String input, boolean explicit) {
        if (!hasValue(input)) return false;
        String[] parts = input.split("[/／、+＋;；,，]+", -1);
        List<String> valid = new ArrayList<>();
        boolean unidentified = false;
        for (String part : parts) {
            String value = part.trim();
            if (COMPLETE_COLOR.matcher(value).matches()) {
                valid.add(value);
            } else if (value.matches("[0-9]{3,4}(?:\\s+[0-9]{3,4})+")) {
                for (String color : value.split("\\s+")) valid.add(color);
            } else if (explicit && !UNKNOWN_COLOR.matcher(value).matches()
                    && value.matches("[\\p{IsHan}]{2,12}(?:\\s+[0-9]{1,3}[%％])?")) {
                valid.add(value);
            } else {
                if (!explicit) return false;
                unidentified = true;
            }
        }
        for (String color : valid) if (!row.colors.contains(color)) row.colors.add(color);
        if (unidentified) review(row, "色号字段有未识别内容");
        return !unidentified;
    }

    private static void extractEmbeddedColors(Row row, String text) {
        Matcher explicit = EXPLICIT_COLOR.matcher(text);
        if (explicit.find()) {
            applyColorList(row, explicit.group(1), true);
            return;
        }
        String candidate = RENEWAL.matcher(text).replaceAll("");
        candidate = candidate.replaceFirst("(?i)^(?:[-—\\s]+|续订[-—\\s]*|补印|补做|加印|补|上件|下件|小件|[A-D]{1,3}[0-9]?[-—\\s]+)+", "");
        if (applyColorList(row, candidate, false)) return;
        // Keep parenthesized position/quantity notes in the original record while parsing known color tokens.
        String unannotated = candidate.replaceAll("[（(][^）)]*[）)]", "").trim();
        unannotated = unannotated.replaceFirst("\\s*[-—]+\\s*(?:上件|下件|小件)$", "");
        if (applyColorList(row, unannotated, false)) return;
        int annotation = candidate.indexOf('(');
        if (annotation < 0) annotation = candidate.indexOf('（');
        if (annotation > 0) applyColorList(row, candidate.substring(0, annotation), false);
        if (row.colors.isEmpty() && candidate.matches("(?s).*(?:[%％]|[0-9]{3,4}(?![0-9])|gray|black|white).*")) review(row, "色号或数字附注待确认");
    }

    private static String normalizeDate(String text) {
        if (!hasValue(text)) return null;
        Matcher date = DATE_VALUE.matcher(text.trim());
        if (!date.matches()) return null;
        int month = Integer.parseInt(date.group(2));
        int day = Integer.parseInt(date.group(3));
        try {
            if (date.group(1) == null) {
                MonthDay.of(month, day);
                return month + "-" + day;
            }
            return LocalDate.of(Integer.parseInt(date.group(1)), month, day).toString();
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static boolean isTableHeading(String raw) {
        return !DESIGN_TOKEN.matcher(raw).find() && (raw.matches("[\\s—―_]+")
                || (raw.contains("人员") && raw.contains("日期") && !raw.matches(".*\\d.*")));
    }

    private static void add(List<Row> rows, Row row) throws IOException {
        if (rows.size() >= MAX_ROWS) throw new IOException("分配记录超过单次支持的 12000 条");
        rows.add(row);
    }

    private static void review(Row row, String reason) {
        if (row.reviewReason == null) row.reviewReason = reason;
        else if (!row.reviewReason.contains(reason)) row.reviewReason += "；" + reason;
    }

    private static boolean hasValue(String value) { return value != null && !value.trim().isEmpty(); }

    private static String joinNotes(String first, String second) {
        if (!hasValue(first)) return hasValue(second) ? second.trim() : null;
        return hasValue(second) ? first.trim() + " " + second.trim() : first.trim();
    }

    private static String joinCells(List<String> cells) {
        return cleanLine(String.join(" ", cells));
    }

    private static String cleanLine(String text) {
        return text.replaceAll("[\\r\\n\\u00a0\\u3000]", " ").trim();
    }
}
