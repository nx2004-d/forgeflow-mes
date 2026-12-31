"""Synthetic daily template. Reuse only the legacy XLSX drawing reader, never its import plan."""

from collections import defaultdict
from dataclasses import dataclass
from datetime import date, datetime
from io import BytesIO
import re
from zipfile import ZipFile

from openpyxl import Workbook, load_workbook
from openpyxl.comments import Comment
from openpyxl.styles import Font, PatternFill
from openpyxl.utils import get_column_letter
from openpyxl.worksheet.datavalidation import DataValidation

from .workbook import image_anchors, sheet_drawings


SHEET_FIELDS = {
    "图号": "designNo", "产品": "productName", "客户": "clientCode", "类型": "businessOrderType",
    "下单日期": "orderDate", "交期": "requestDate", "数量": "quantity",
    "材料": "materialDescription", "工艺": "processRequirements", "包装": "packagingRequirements",
    "配件": "accessoryRequirements", "抛光": "polishingRequirements", "电镀": "platingRequirements",
    "背面": "backRequirements", "尺寸": "sizeDescription", "厚度": "thicknessDescription",
    "生产说明": "productionInstructions",
}
FLAGS = {
    "是否制胚": "blank", "是否电镀": "plating", "是否上色": "coloring", "是否印刷": "print",
    "是否打样": "sample", "复用模具": "reuse", "立体稿核对": "artwork3d",
}
TEXT = {
    "工艺": "craft", "材料": "material", "电镀厂": "platingFactory", "印刷人员": "printOperator",
    "印刷工艺": "printMethod", "上色要求": "colorNote", "印刷用色": "printColorNote",
}
ENUMS = {
    "工序顺序": ("sequence", {"先电镀后上色": "PLATE_FIRST", "先上色后电镀": "COLOR_FIRST"}),
    "确认方式": ("confirmation", {"分阶段": "STAGED", "最终": "FINAL"}),
}
COUNTS = {"模具套数": "mouldCount", "打样数量": "sampleQuantity"}
HEADERS = (
    "流水号", "图号", "图稿", "客户", "业务员", "产品", "数量", "下单日期", "交期", "材料", "工艺",
    "是否制胚", "刻模人员", "模具套数", "是否电镀", "电镀厂", "是否上色", "上色要求",
    "是否印刷", "印刷工艺", "印刷人员", "印刷用色", "是否打样", "打样数量", "确认方式",
    "工序顺序", "立体稿核对", "包装", "配件", "类型", "续单来源流水号", "复用模具",
    "抛光", "电镀", "背面", "尺寸", "厚度", "生产说明", "备注", "变更说明",
)
MAX_FILE = 64 * 1024 * 1024


class InvalidInput(ValueError):
    """An actionable input error which is safe to include in the local report."""


@dataclass
class Row:
    number: int
    values: dict
    artwork: dict | None
    issue: str = ""


def write_template(path, sheet):
    book = Workbook()
    ws = book.active
    ws.title = sheet
    ws.append(HEADERS)
    ws.freeze_panes = "D2"
    tips = {
        "流水号": "固定生产流水号，最多 18 位。超过 15 位请存为文本，续单须用新流水号。",
        "图稿": "在本单本行此列嵌入一张 PNG 或 JPEG 黑白原稿，左上角放在单元格内。请勿使用链接。",
        "业务员": "使用系统人员选项中的完整名称，重名请联系主管核对。",
        "刻模人员": "需要制胚时填写已授权刻模岗位人员的完整名称。",
        "模具套数": "普通制胚新单留空按一套。复用旧模时沿用来源单已登记的套数；已有单据留空保留原套数。多套按实填写。",
        "是否打样": "填写是或否。需要时填写件数及确认方式。空白待核，打样费用不代表生产指令。",
        "变更说明": "仅在核实已有订单需要修改时填写。备注单独修改，关键变更由主管审批。",
    }
    ws.row_dimensions[1].height = 24
    for index, title in enumerate(HEADERS, 1):
        letter = get_column_letter(index)
        column = ws.column_dimensions[letter]
        column.width = 21 if title in ("流水号", "图号", "续单来源流水号") else 16
        cell = ws.cell(1, index)
        cell.font = Font(bold=True, color="FFFFFF")
        cell.fill = PatternFill("solid", fgColor="17695C" if title in FLAGS else "153454")
        if title in tips:
            cell.comment = Comment(tips[title], "FORGEFLOW")
        if title in ("流水号", "续单来源流水号", "图号", "客户"):
            column.number_format = "@"
        if title in FLAGS or title in ENUMS:
            choices = "是,否" if title in FLAGS else ",".join(ENUMS[title][1])
            allowed = DataValidation(type="list", formula1=f'"{choices}"', allow_blank=True,
                                     showErrorMessage=True, error="请从选项中选择，未确认请留空")
            ws.add_data_validation(allowed)
            allowed.add(f"{letter}2:{letter}20001")
    with path.open("xb") as output:
        book.save(output)
    book.close()


def column_names(mapping):
    # Aliases are explicit. In particular the old financial "打样" is not a production switch.
    if not isinstance(mapping, dict) or mapping.keys() - set(HEADERS):
        raise InvalidInput("映射必须使用日常模板列名")
    result = {}
    for title in HEADERS:
        alias = mapping.get(title, title)
        if not isinstance(alias, str) or not alias.strip() or alias.strip() in result:
            raise InvalidInput("映射列名不能为空或重复")
        result[alias.strip()] = title
    return result


def drawings(archive, sheet):
    parts = archive.infolist()
    if (len(parts) > 10000 or len(set(archive.namelist())) != len(parts)
            or sum(p.file_size for p in parts) > MAX_FILE * 2
            or any(p.flag_bits & 1 for p in parts)):
        raise InvalidInput("工作簿过大、加密或包含重复部件")
    for part in parts:
        if part.filename.endswith((".xml", ".rels")):
            data = archive.read(part)
            if b"<!DOCTYPE" in data or b"<!ENTITY" in data:
                raise InvalidInput("工作簿包含不支持的 XML 声明")
    result = defaultdict(list)
    part = sheet_drawings(archive).get(sheet)
    cache = {}
    if part:
        for image in image_anchors(archive, part, {}):
            if (image["image_error"] or image["format"] not in ("png", "jpeg")
                    or image["size"] > 10 * 1024 * 1024 or image["width"] * image["height"] > 40000000):
                image["issue"] = "请提供 10MB 和 4000 万像素以内的有效 PNG/JPEG 图稿"
            else:
                name = image["part"]
                if name not in cache:
                    cache[name] = archive.read(name)
                image["bytes"] = cache[name]
            result[image["row"]].append(image)
    return result


def read_rows(snapshot, sheet, names):
    """Parse the whole stable snapshot before making the first API call."""
    with ZipFile(BytesIO(snapshot)) as archive:
        pictures = drawings(archive, sheet)
    book = load_workbook(BytesIO(snapshot), read_only=True, data_only=False, keep_links=False)
    try:
        if sheet not in book.sheetnames:
            raise InvalidInput("指定工作表不存在，请核对工作表名称")
        ws = book[sheet]
        if (ws.max_row or 0) > 20001 or (ws.max_column or 0) > 256:
            raise InvalidInput("单张日常工作表最多 20000 行、256 列")
        cells = ws.iter_rows()
        fields = {}
        for index, cell in enumerate(next(cells, ()), 1):
            title = names.get(str(cell.value).strip())
            if title:
                if title in fields:
                    raise InvalidInput(f"表头「{title}」重复，请调整列名或映射")
                fields[title] = index
        if "流水号" not in fields:
            raise InvalidInput("未映射生产流水号，请使用日常开单模板，不能直接使用历史表")
        rows = []
        for number, cells_in_row in enumerate(cells, 2):
            if number > 20001 or len(cells_in_row) > 256:
                raise InvalidInput("单张日常工作表最多 20000 行、256 列")
            values, issue = {}, ""
            for title, index in fields.items():
                if index > len(cells_in_row):
                    continue
                cell = cells_in_row[index - 1]
                value = cell.value.strip() if isinstance(cell.value, str) else cell.value
                if cell.data_type in ("f", "e"):
                    issue = f"请把「{title}」公式或错误值替换为核实后的值"
                elif value not in (None, ""):
                    values[title] = value
            images = pictures.pop(number, [])
            if not (values or images or issue):
                continue
            image = images[0] if len(images) == 1 else None
            if len(images) > 1 or (image and image["column"] != fields.get("图稿")):
                issue = "图稿位置不明确，请将一张原图锚定在本行图稿列"
            elif image and image.get("issue"):
                issue = image["issue"]
            rows.append(Row(number, values, image, issue))
        if pictures:
            raise InvalidInput("存在未对应开单行的图稿，请检查图片锚点")
        return rows
    finally:
        book.close()


def serial(value):
    if not isinstance(value, str) and len(str(value)) > 15:
        raise InvalidInput("请将超过 15 位的流水号作为文本填写，避免 Excel 舍入")
    if not re.fullmatch(r"[0-9]{1,18}", str(value)) or int(value) <= 0:
        raise InvalidInput("请填写 1 至 18 位正整数生产流水号")
    return str(int(value)).zfill(6)


def quantity(title, value):
    if not re.fullmatch(r"[0-9]{1,12}", str(value)) or int(value) <= 0:
        raise InvalidInput(f"请将「{title}」填写为正整数")
    return int(value)


def employee(options, group, title, name):
    matches = [item["userId"] for item in options[group] if item["name"] == name]
    if len(matches) != 1:
        raise InvalidInput(f"「{title}」未指定、不在授权名单或同名，请核对系统人员选项")
    return int(matches[0])


def make_payload(row, options):
    values = row.values
    sheet = {key: str(values[name]) for name, key in SHEET_FIELDS.items() if name in values}
    sheet["quantity"] = quantity("数量", values.get("数量"))
    for title in ("下单日期", "交期"):
        if title in values:
            raw = values[title]
            try:
                day = raw.date() if isinstance(raw, datetime) else date.fromisoformat(str(raw))
                sheet[SHEET_FIELDS[title]] = day.isoformat()
            except ValueError:
                raise InvalidInput(f"「{title}」应使用日期或 YYYY-MM-DD") from None
    spec = {key: str(values[name]) for name, key in TEXT.items() if name in values}
    for name, key in FLAGS.items():
        if name in values:
            value = values[name]
            if value in (True, "是", "1"):
                spec[key] = True
            elif value in (False, "否", "0", "无需"):
                spec[key] = False
            else:
                raise InvalidInput(f"「{name}」请填是或否，不确定请留空待核")
    for name, (key, choices) in ENUMS.items():
        if name in values:
            value = choices.get(values[name], values[name])
            if value not in choices.values():
                raise InvalidInput(f"「{name}」请填{'或'.join(choices)}")
            spec[key] = value
    for name, key in COUNTS.items():
        if name in values:
            spec[key] = quantity(name, values[name])
    spec["salesUserId"] = employee(options, "sales", "业务员", values.get("业务员"))
    if "刻模人员" in values:
        spec["mouldUserId"] = employee(options, "mould", "刻模人员", values["刻模人员"])
    if row.artwork:
        spec["artworkSha256"] = row.artwork["sha256"]
    payload = {
        "source": "EXCEL", "serialNo": serial(values.get("流水号")), "productionSheet": sheet,
        "execution": spec,
    }
    if "备注" in values:
        payload["orderInfo"] = {"remark": str(values["备注"])}
    return payload
