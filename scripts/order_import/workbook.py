"""Read the current 27-column FORGEFLOW order workbook and preserve its source data."""

import datetime
import decimal
import hashlib
import io
import os
import pathlib
import posixpath
import re
import shutil
import tempfile
import uuid
import zipfile
from xml.etree import ElementTree as ET

import openpyxl
from PIL import Image

NS = {
    "s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main",
    "r": "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
    "p": "http://schemas.openxmlformats.org/package/2006/relationships",
    "x": "http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing",
    "a": "http://schemas.openxmlformats.org/drawingml/2006/main",
}


def digest_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def rels(z, part):
    path = posixpath.join(
        posixpath.dirname(part), "_rels", posixpath.basename(part) + ".rels"
    )
    if path not in z.namelist():
        return {}
    out = {}
    for r in ET.fromstring(z.read(path)):
        if r.get("TargetMode") == "External":
            raise ValueError("外部关系不允许: " + part)
        target = r.get("Target", "")
        target = posixpath.normpath(
            target.lstrip("/")
            if target.startswith("/")
            else posixpath.join(posixpath.dirname(part), target)
        )
        if not target.startswith("xl/"):
            raise ValueError("无效关系路径")
        out[r.get("Id")] = (r.get("Type", ""), target)
    return out


def sheet_drawings(z):
    root = ET.fromstring(z.read("xl/workbook.xml"))
    rr = rels(z, "xl/workbook.xml")
    result = {}
    for s in root.findall("s:sheets/s:sheet", NS):
        name = s.get("name")
        rid = s.get("{%s}id" % NS["r"])
        sheet = rr[rid][1]
        sr = rels(z, sheet)
        doc = ET.fromstring(z.read(sheet))
        draw = doc.find("s:drawing", NS)
        if draw is not None:
            drid = draw.get("{%s}id" % NS["r"])
            result[name] = sr[drid][1]
    return result


def image_anchors(z, part, cache):
    result = []
    rr = rels(z, part)
    root = ET.fromstring(z.read(part))
    for index, anchor in enumerate(root):
        if anchor.tag.rsplit("}", 1)[-1] not in ("oneCellAnchor", "twoCellAnchor"):
            raise ValueError("不支持的图片锚点")
        origin = anchor.find("x:from", NS)
        pic = anchor.find("x:pic", NS)
        blip = pic.find(".//a:blip", NS) if pic is not None else None
        if origin is None or blip is None:
            raise ValueError("图片锚点缺失位置信息")
        rid = blip.get("{%s}embed" % NS["r"])
        rel = rr.get(rid)
        if not rel or not rel[0].endswith("/image"):
            raise ValueError("图片关系无效")
        name = rel[1]
        if name not in cache:
            h = hashlib.sha256()
            size = 0
            prefix = b""
            with z.open(name) as f:
                for chunk in iter(lambda: f.read(1024 * 1024), b""):
                    if size == 0:
                        prefix = chunk[:12]
                    size += len(chunk)
                    h.update(chunk)
            fmt = (
                "png"
                if prefix.startswith(b"\x89PNG\r\n\x1a\n")
                else "jpeg"
                if prefix.startswith(b"\xff\xd8\xff")
                else "unknown"
            )
            try:
                with z.open(name) as image_file:
                    with Image.open(image_file) as image:
                        width, height = image.size
                        image.verify()
                with z.open(name) as image_file:
                    with Image.open(image_file) as image:
                        image.load()
                image_error = None
            except Exception as exc:
                width = height = None
                image_error = type(exc).__name__
            cache[name] = {
                "sha256": h.hexdigest(),
                "size": size,
                "format": fmt,
                "width": width,
                "height": height,
                "image_error": image_error,
            }
        end = anchor.find("x:to", NS)

        def position(element):
            if element is None:
                return None
            return {
                "row": int(element.find("x:row", NS).text) + 1,
                "column": int(element.find("x:col", NS).text) + 1,
                "row_offset": int(element.find("x:rowOff", NS).text),
                "column_offset": int(element.find("x:colOff", NS).text),
            }

        result.append(
            {
                "anchor_index": index,
                "row": int(origin.find("x:row", NS).text) + 1,
                "column": int(origin.find("x:col", NS).text) + 1,
                "from": position(origin),
                "to": position(end),
                "part": name,
                **cache[name],
            }
        )
    return result


def json_value(value):
    if isinstance(value, (datetime.datetime, datetime.date, datetime.time)):
        return {"type": type(value).__name__, "value": value.isoformat()}
    if isinstance(value, decimal.Decimal):
        return {"type": "decimal", "value": str(value)}
    if value is None or isinstance(value, (str, int, float, bool)):
        return value
    raise ValueError("不支持的单元格类型: " + type(value).__name__)


FINANCE = {
    "单价": "unit_price",
    "模费": "mold_fee",
    "打样": "sample_amount",
    "运费": "freight",
    "金额": "amount",
    "含样运金额": "amount_with_sample_freight",
    "已付金额": "paid_amount",
    "付款交易号": "payment_reference",
}


TEXT = {
    "类型": "business_order_type",
    "产品": "product_name",
    "包装": "packaging_requirements",
    "工艺": "process_requirements",
    "客户": "client_code",
    "PO#": "purchase_order_no",
    "图号": "design_no",
    "抛光": "polishing_requirements",
    "电镀": "plating_requirements",
    "配件": "accessory_requirements",
    "背面": "back_requirements",
    "尺寸": "size_description",
    "材料": "material_description",
    "厚度": "thickness_description",
}


LENGTH = {
    "business_order_type": 32,
    "product_name": 255,
    "packaging_requirements": 500,
    "process_requirements": 500,
    "client_code": 64,
    "purchase_order_no": 128,
    "design_no": 128,
    "polishing_requirements": 500,
    "plating_requirements": 500,
    "accessory_requirements": 500,
    "back_requirements": 500,
    "size_description": 255,
    "material_description": 255,
    "thickness_description": 255,
    "payment_reference": 512,
    "remark": 500,
}


NAMESPACE = uuid.UUID("a591c3f3-26d3-4f52-bdd0-329be2d20712")


def text(value, column):
    if value is None:
        return None
    if isinstance(value, dict):
        raise ValueError("Unsupported date or cell type in " + column)
    v = str(value)
    if "\x00" in v or len(v) > LENGTH[column]:
        raise ValueError("Field length or character validation failed: " + column)
    return v


def number(value, scale, precision, policy="reject"):
    if value is None:
        return None
    if isinstance(value, bool) or isinstance(value, dict):
        raise ValueError("Invalid numeric type")
    raw = str(value)
    if "*" in raw:
        if policy != "multiply" or not re.fullmatch(
            "[0-9]+(?:\\.[0-9]+)?\\*[0-9]+(?:\\.[0-9]+)?", raw
        ):
            raise ValueError("Unapproved or invalid quantity expression")
        left, right = raw.split("*")
        d = decimal.Decimal(left) * decimal.Decimal(right)
    else:
        if not re.fullmatch("[0-9]+(?:\\.[0-9]+)?", raw):
            raise ValueError("Invalid decimal value")
        d = decimal.Decimal(raw)
    if (
        not d.is_finite()
        or d < 0
        or max(0, -d.as_tuple().exponent) > scale
        or (d.adjusted() + 1 > precision - scale)
    ):
        raise ValueError("Decimal precision exceeds existing column")
    return d


def date(value):
    if value is None:
        return None
    if isinstance(value, dict) and value.get("type") in ("date", "datetime"):
        value = value["value"][:10]
    if isinstance(value, str):
        raw = value.strip()
        if not raw:
            return None
        match = re.fullmatch(r"([1-9][0-9]{3})([-/])([0-9]{1,2})\2([0-9]{1,2})", raw)
        if match:
            try:
                return datetime.date(*map(int, match.group(1, 3, 4))).isoformat()
            except ValueError:
                pass
    raise ValueError("请核对实际日期，使用年-月-日或年/月/日（四位年份）")


def fields(row, policy):
    raw = row["fields"]
    out = {column: text(raw[header], column) for header, column in TEXT.items()}
    if not out["product_name"] or not out["product_name"].strip():
        raise ValueError("Product name is empty")
    for key, column in (("下单日期", "order_date"), ("交期", "request_date")):
        try:
            out[column] = date(raw[key])
        except ValueError as error:
            raise ValueError(f"{key}：{error}") from None
    out["remark"] = text(row["derived_history"]["mergedRemark"], "remark")
    qty = (
        None
        if policy == "preserve"
        and isinstance(raw["数量"], str)
        and ("*" in raw["数量"])
        else number(raw["数量"], 2, 14, policy)
    )
    out["quantity"] = qty if qty is not None else decimal.Decimal(0)
    out["quantity_specified"] = int(qty is not None)
    finance = {}
    for header, column in FINANCE.items():
        finance[column] = (
            text(raw[header], column)
            if column == "payment_reference"
            else number(raw[header], 4 if column == "unit_price" else 2, 18)
        )
    return (out, finance)


def atomic_bytes(path, data, expected_hash):
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    if any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError("Symbolic links forbidden in private storage")
    if os.name != "nt" and path.parent.stat().st_mode & 0o077:
        raise ValueError("Private asset directory permissions are too broad")
    if path.exists():
        if not path.is_file() or digest_file(path) != expected_hash:
            raise ValueError("Existing private file has different content")
        return
    fd, name = tempfile.mkstemp(prefix=".history-", suffix=".part", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        if digest_file(name) != expected_hash:
            raise ValueError("Temporary file checksum mismatch")
        if os.name != "nt":
            os.chmod(name, 0o600)
        os.replace(name, path)
    finally:
        if os.path.exists(name):
            os.unlink(name)


def archive_source(source, target, sha):
    target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    if any(x.is_symlink() for x in (target, *target.parents)):
        raise ValueError("Symbolic links forbidden in archive")
    if target.exists():
        if digest_file(target) != sha:
            raise ValueError("Existing source archive hash mismatch")
        return
    fd, name = tempfile.mkstemp(prefix=".source-", suffix=".part", dir=target.parent)
    try:
        with os.fdopen(fd, "wb") as dst, open(source, "rb") as src:
            shutil.copyfileobj(src, dst, 1024 * 1024)
            dst.flush()
            os.fsync(dst.fileno())
        if digest_file(name) != sha:
            raise ValueError("Archived source hash mismatch")
        if os.name != "nt":
            os.chmod(name, 0o600)
        os.replace(name, target)
    finally:
        if os.path.exists(name):
            os.unlink(name)


MAIN_HEADERS = [
    "类型",
    "产品",
    "包装",
    "工艺",
    "下单日期",
    "交期",
    "客户",
    "PO#",
    "图号",
    "数量",
    "图稿",
    "备注",
    "单价",
    "模费",
    "打样",
    "运费",
    "金额",
    "含样运金额",
    "已付金额",
    "付款交易号",
    "抛光",
    "电镀",
    "配件",
    "背面",
    "尺寸",
    "材料",
    "厚度",
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def write_verified(path, data, expected_hash):
    path = pathlib.Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        require(
            path.is_file() and digest_file(path) == expected_hash,
            "Existing private artwork differs",
        )
        return
    path.write_bytes(data)
    require(digest_file(path) == expected_hash, "Private artwork checksum differs")


def source_amounts(values, metadata, row, order, finance):
    """Keep source cells intact. Only evaluate the reviewed same-row formulas."""
    base = order["quantity"] * finance["unit_price"]
    mold = finance["mold_fee"] or 0
    extras = (finance["sample_amount"] or 0) + (finance["freight"] or 0)
    amount = None
    result = {}
    for header, estimate in (("金额", base + mold), ("含样运金额", base + mold + extras)):
        formula = metadata[header].get("formula")
        source = values[header]
        calculated = None
        if formula:
            expression = re.sub(r"\s+", "", formula).upper()
            if header == "金额":
                match = re.fullmatch(rf"=J{row}\*M{row}(\+N{row})?([+-][0-9]+(?:\.[0-9]+)?)?", expression)
                if match:
                    calculated = base + (mold if match[1] else 0) + decimal.Decimal(match[2] or "0")
            elif expression in (f"=Q{row}+O{row}+P{row}", f"=SUM(Q{row},O{row}:P{row})"):
                calculated = (amount or 0) + extras
            require(calculated is not None or source is not None,
                    f"{header}公式未核准且无缓存结果，请人工核对并保存金额")
        try:
            value = number(source, 12, 28) if source is not None else calculated
        except ValueError:
            raise ValueError(f"{header}不是有效金额，请人工核对") from None
        if header == "金额":
            amount = value
        cents = decimal.Decimal("0.01")
        estimated = estimate.quantize(cents, rounding=decimal.ROUND_HALF_UP)
        accepted = value.quantize(cents, rounding=decimal.ROUND_HALF_UP) if value is not None else None
        finance[FINANCE[header]] = number(accepted, 2, 18)
        result[header] = {
            "source": "formula" if formula else "manual" if source is not None else "blank",
            "formulaResult": str(calculated) if calculated is not None else None,
            "estimate": str(estimated),
            "proposed": str(accepted) if accepted is not None else None,
            "review": (accepted is not None and accepted != estimated)
                      or (not formula and accepted != value)
                      or bool(formula and (calculated is None or source is not None and calculated != value)),
        }
    return result


def artwork_suffix(anchor):
    require(anchor["format"] in ("jpeg", "png") and not anchor["image_error"],
            f"第 {anchor['row']} 行图稿无效，请提供可读取的 JPEG 或 PNG")
    return ".jpg" if anchor["format"] == "jpeg" else ".png"


def build_plan(source, sheet_name, directory):
    source_hash = digest_file(source)
    workbook_formula = openpyxl.load_workbook(source, read_only=True, data_only=False)
    workbook_values = openpyxl.load_workbook(source, read_only=True, data_only=True)
    try:
        sheet_formula = workbook_formula[sheet_name]
        sheet_values = workbook_values[sheet_name]
        headers = [
            cell.value
            for cell in next(sheet_formula.iter_rows(min_row=1, max_row=1, max_col=27))
        ]
        require(
            headers == MAIN_HEADERS,
            "Current workbook columns differ from the reviewed 27-column layout",
        )
        rows = []
        for row_number, (row_formula, row_value) in enumerate(
            zip(
                sheet_formula.iter_rows(min_row=2, max_col=27),
                sheet_values.iter_rows(min_row=2, max_col=27),
            ),
            start=2,
        ):
            if not any(cell.value is not None for cell in row_formula):
                continue
            values = {
                header: json_value(cell.value)
                for header, cell in zip(MAIN_HEADERS, row_value)
            }
            formulas = {
                header: {
                    "data_type": cell.data_type,
                    "number_format": cell.number_format,
                    **({"formula": cell.value} if cell.data_type == "f" else {}),
                }
                for header, cell in zip(MAIN_HEADERS, row_formula)
            }
            quantity = values["数量"]
            unit_price = values["单价"]
            require(
                isinstance(quantity, (int, float))
                and isinstance(unit_price, (int, float)),
                f"第 {row_number} 行：Quantity or unit price is not numeric",
            )
            raw = {
                "source_sha256": source_hash,
                "sheet": sheet_name,
                "row": row_number,
                "fields": values,
                "cell_metadata": formulas,
                "derived_history": {"mergedRemark": values["备注"]},
            }
            normalized = dict(values, 金额=None, 含样运金额=None)
            try:
                for name in ("下单日期", "交期", "模费", "打样", "运费"):
                    require(not formulas[name].get("formula") or values[name] is not None,
                            f"{name}公式没有缓存结果，请人工核对")
                sheet, finance = fields(
                    {"fields": normalized, "derived_history": raw["derived_history"]},
                    "reject",
                )
                raw["derived_history"]["amounts"] = source_amounts(values, formulas, row_number, sheet, finance)
            except (ValueError, decimal.InvalidOperation) as error:
                raise ValueError(f"第 {row_number} 行：{error}") from None
            rows.append({"raw": raw, "sheet": sheet, "finance": finance})
        require(rows, "订单工作表没有可导入的订单")
    finally:
        workbook_formula.close()
        workbook_values.close()

    with zipfile.ZipFile(source) as archive:
        drawings = sheet_drawings(archive)
        anchors = (
            image_anchors(archive, drawings[sheet_name], {})
            if sheet_name in drawings
            else []
        )
        counts = {}
        for anchor in anchors:
            require(
                anchor["column"] == 11, "Artwork is not anchored in the artwork column"
            )
            require(
                anchor["row"] in {row["raw"]["row"] for row in rows},
                "Artwork is not attached to an order row",
            )
            counts[anchor["row"]] = counts.get(anchor["row"], 0) + 1
            anchor["order_within_row"] = counts[anchor["row"]]
            raw = archive.read(anchor["part"])
            write_verified(
                directory / (anchor["sha256"] + artwork_suffix(anchor)), raw, anchor["sha256"]
            )
            with Image.open(io.BytesIO(raw)) as image:
                width = min(image.width, 640)
                height = max(1, image.height * width // image.width)
                buffer = io.BytesIO()
                image.convert("RGBA").resize(
                    (width, height), Image.Resampling.BICUBIC
                ).save(buffer, format="PNG")
                thumb = buffer.getvalue()
            thumb_hash = hashlib.sha256(thumb).hexdigest()
            write_verified(
                directory / (anchor["sha256"] + ".thumb.png"), thumb, thumb_hash
            )
            anchor["stored_sha256"] = anchor["sha256"]
            anchor["stored_size"] = anchor["size"]
            anchor["thumb_sha256"] = thumb_hash
    return {
        "name": sheet_name,
        "sha": source_hash,
        "source": source,
        "rows": rows,
        "anchors": anchors,
        "directory": directory,
    }


def load_auxiliary(source):
    workbook = openpyxl.load_workbook(source, read_only=True, data_only=False)
    try:
        if "_FF_META" not in workbook.sheetnames:
            return {}
        sheet = workbook["_FF_META"]
        rows = []
        for row in sheet.iter_rows():
            if any(cell.value is not None for cell in row):
                rows.append(
                    {
                        "row": row[0].row,
                        "values": [json_value(cell.value) for cell in row],
                        "cell_metadata": [
                            {
                                "data_type": cell.data_type,
                                "number_format": cell.number_format,
                            }
                            for cell in row
                        ],
                    }
                )
        return {"_FF_META": rows}
    finally:
        workbook.close()
