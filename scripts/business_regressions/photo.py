"""Archive an image against a specific operation without reporting progress."""

from hashlib import sha256
from pathlib import Path
from uuid import uuid4

from .route import check_standard_route


def flow_state(env, order_id):
    return env.sql(f"""
        SELECT status FROM pro_workorder WHERE workorder_id = {order_id};
        SELECT * FROM badge_order_flow WHERE workorder_id = {order_id};
        SELECT * FROM badge_order_stage WHERE workorder_id = {order_id} ORDER BY seq_no;
        SELECT * FROM badge_order_flow_event WHERE workorder_id = {order_id} ORDER BY event_id;
    """)


def check_photo(env):
    order_id = env.legacy_fixture(f"CI-PHOTO-{env.run_id}", "Synthetic stage-photo fixture")
    check_standard_route(env.sql(f"""
        SELECT GROUP_CONCAT(workshop_code_snapshot ORDER BY seq_no)
        FROM badge_order_stage WHERE workorder_id = {order_id} AND seq_no > 0;
    """))
    flow = env.sql(f"""
        SELECT s.stage_id, s.attempt_no, f.version, f.current_stage_id
        FROM badge_order_stage s JOIN badge_order_flow f ON s.flow_id = f.flow_id
        WHERE s.workorder_id = {order_id} AND s.workshop_code_snapshot = 'FORGEFLOW-N002';
    """)
    stage_id, attempt, version, current_stage = map(int, flow.split("\t"))
    assert stage_id != current_stage, "Fixture must upload to the mould-photo stage while another stage is current"
    before = flow_state(env, order_id)
    endpoint = f"/mes/orders/{order_id}/stage-photos"
    assert env.admin.call(endpoint)["data"] == [], "New order already has stage photos"
    fixture = Path(__file__).resolve().parents[2] / "web/tests/e2e/fixtures/synthetic-image.png"
    image = fixture.read_bytes()
    operation_id = str(uuid4())
    uploaded = env.admin.call(endpoint, "POST", form={
        "stageId": stage_id,
        "attemptNo": attempt,
        "operationId": operation_id,
        "expectedVersion": version,
        "file": ("synthetic-stage-photo.png", "image/png", image),
    })["data"]
    photos = env.admin.call(endpoint)["data"]
    assert len(photos) == 1, f"Expected exactly one archived photo, found {len(photos)}"
    saved = photos[0]
    assert int(saved["photoId"]) == int(uploaded["photoId"]), "Read-back photo ID differs from upload"
    assert int(saved["workorderId"]) == order_id and int(saved["stageId"]) == stage_id, "Wrong photo binding"
    assert int(saved["attemptNo"]) == attempt and saved["operationId"] == operation_id, "Wrong attempt or operation"
    assert saved["kind"] == "STAGE_PHOTO" and saved["originalFilename"] == "synthetic-stage-photo.png"
    assert uploaded["progressApplied"] is False and saved["progressApplied"] is False
    assert saved["contentUrl"] == f'{endpoint}/{saved["photoId"]}/content', "Wrong content URL"
    headers, content = env.admin.request(saved["contentUrl"])
    assert headers.get_content_type() == "image/png", "Wrong read-back MIME type"
    assert content == image, "Read-back image bytes differ from the upload"
    digest = sha256(image).hexdigest()
    assert env.sql(f"SELECT sha256 FROM badge_order_stage_photo WHERE operation_id = '{operation_id}'") == digest
    assert flow_state(env, order_id) == before, "Archive upload changed the order status, flow, stages or timeline"
    return f"FORGEFLOW-N002, PNG SHA-256 {digest}, progress and timeline unchanged"
