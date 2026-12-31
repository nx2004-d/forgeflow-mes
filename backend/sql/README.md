# FORGEFLOW MES Database Files

### Shipment and customer confirmation

Run the migration runner with `20261223_01_shipping.sql` and `20261223_02_packaging.sql` before starting this code. They add evidence, assignment, confirmation, after-sales and packing records. Historical shipments stay as recorded. No synthetic confirmations, sales assignments or role grants are created by these migrations. Use an explicitly authorized sales assignment before processing a new shipment for an older order. Keep the evidence volume and tables with their order data on rollback. Never reopen dispatch through the earlier write API during a rollback.

- `forgeflow_schema.sql` contains table definitions only. It is safe to keep in Git, but it drops and recreates tables and must only be run for a new, empty installation.
- `bootstrap/forgeflow_standard_seed.sql` contains sanitized FORGEFLOW system configuration. It intentionally excludes business and authentication data.
- `migrations/` contains incremental FORGEFLOW MES database changes.
- `quartz.sql` contains Quartz scheduler tables.
- `local/` is ignored by Git and is reserved for full local database exports.

Use `bin/init-forgeflow-database.sh` (macOS/Linux) or `bin/init-forgeflow-database.cmd` (Windows) instead of importing these files manually. The initializer sets a per-installation administrator password and verifies the resulting menu and reference data.

## Printing photo classification upgrade

Apply `migrations/20261125_01_printing_photo_classification.sql` to an existing installation after `20261124_03_printing_order_photos.sql`. It adds the classification and confirmed order links for new printing photos. Existing photo attachments and order rows are preserved. Verify that both tables exist, the legacy attachment count is unchanged, and a classified photo can link to its confirmed orders in an isolated test database. A fresh installation already has both tables in `forgeflow_schema.sql`.

The three `20261127` printing migrations allow unrecorded dispatch dates and add artwork cover and photo type preference tables. Apply them in filename order to an existing installation. The standard schema includes these changes for fresh databases.

## Coloring defect details

Apply `migrations/20261202_01_coloring_defects.sql` after `20261201_01_coloring_work.sql` and before starting the updated backend on an existing database. The migration adds defect details and their rework links. Earlier reports keep their original reason and quantities and remain readable. In an isolated test database, verify that a report with two reasons stores both rows and that reinspection reduces the remaining quantity for the selected reason.

Apply `migrations/20261203_01_coloring_inspection_photos.sql` after the coloring work and defect migrations. New quality inspection photos are linked to the inspection action; existing report photos are preserved and remain readable.

## Coloring workbench v2 (independent data source)

Apply the coloring migrations to an existing installation before starting the updated backend, in this order: `migrations/20261201_01_coloring_work.sql`, `migrations/20261202_01_coloring_defects.sql`, `migrations/20261203_01_coloring_inspection_photos.sql`, `migrations/20261204_01_coloring_v2.sql`, `migrations/20261205_02_coloring_v2_progress.sql`, `migrations/20261205_03_coloring_v2_assignment_edit.sql`. The order matters: the progress tables depend on the job table, and the last script adds columns with `ALTER TABLE`, so it fails on a database where those columns already exist. The scripts add the independent coloring tables (`mes_coloring_job`, `mes_coloring_assignment`, `mes_coloring_assignment_log`, `mes_coloring_progress`, `mes_coloring_progress_photo`, `mes_coloring_inspection`, `mes_coloring_report`) and the `coloring_operator` role with its `mes:coloring:work` permission. Assignment rows are append-only history: each add/append writes a new row. Fresh installations already have every coloring table in `forgeflow_schema.sql` and the role in `forgeflow_standard_seed.sql`.

The coloring workstation account is not seeded and no password is committed. Provision it after deployment with `scripts/provision-coloring-account.ps1`, which creates the account through `/system/user` and grants the `coloring_operator` role, or create it manually under "System management -> Users" with that role assigned. In an isolated test database, verify that appending two assignments keeps both rows, that a report advances the linked work order stage, and that the operator can log in while `admin` remains read-only.

## Coloring handoff and production photo upgrades

After the base coloring v2 migrations, apply the missing coloring migrations from `20261209_01_coloring_feedback.sql` through `20261209_03_coloring_inspection_by_assignment.sql` in order. The third migration adds assignment-level inspection and preserves the existing task-level inspection rows.

After the base stamping, plating, and stage-photo migrations, apply `20261211_01_stamping_inspection_photos.sql`, `20261211_02_stage_exceptions.sql`, `20261211_03_stage_exception_native.sql`, and `20261211_04_coating_proof_photos.sql` in order. Verify the signed plating quantity reaches coloring, a completed coloring report leaves printing ready to receive, and stamping and coating photos open in the order's full progress gallery. Fresh installations get the same tables from `forgeflow_schema.sql`. Environments using the stage handoff workflow enable `forgeflow.flow.stageHandoffs.enabled` after the schema is ready and build the web client with `VITE_ENABLE_STAGE_HANDOFF=true`.

### Retire the product-photo stage

Fresh installations create 13 enabled workshops. Both order entry and Excel import use the enabled workshop list. The standard printing sequence ends with N015 → N016 → N017 → N020 → N021.

For upgrades, first verify the plating ledger, printing movement and stage exception migrations are installed. Pause writes, verify a backup and run `migrations/20261215_01_retire_product_photo_stage.sql` with the MySQL client before starting the updated backend. The client must support `DELIMITER` and the account must be able to create and drop a procedure and temporary tables. The migration disables N018, moves its positive sequence number below archived stages and closes the gap on unfinished routes. Current N018 orders enter packaging in `WAIT_RECEIVE` with one arrival event. The migration preserves the original stage, photos, receipts, quantities and closed or canceled routes.

If a guard reports a work order, the route changes roll back. Resolve the reported pending handoff, rework, disputed receipt, quantity mismatch or route conflict with the responsible departments before rerunning. To roll back a successful cutover, keep writes paused and restore the matching database backup and previous application together.

Run `python backend/sql/tests/retire_product_photo_stage.py <mysql-container>` from the repository root against a disposable, empty, pre-upgrade `forgeflow_test` database. It leaves eight synthetic orders for inspection and checks the guard rollbacks, preserved records, packaging arrival, unaffected routes and idempotent rerun. On a fresh install, verify one web order and one Excel import both omit N018.

Never commit customer, order, account, scan, token, or mini-program binding data.

## Coordination and count reviews

The empty installation schema includes the coordination tables. For an existing database apply `migrations/20261217_01_coordination.sql` after the workshop migration, before replacing the service. It only creates the three new tables. On an isolated database, run it twice, confirm `mes_coordination_case`, `mes_coordination_task` and `mes_coordination_event` remain empty and compare the numbers of orders, receipts, inspections and shipments with their pre-migration counts.

Use distinct enabled accounts for creator, supervisor, sender and receiver. Start a CHECK on an active order and verify that only the selected supervisor can take and assign it. The first count must not enable completion. Try two different counts, a recount with matching numbers, then completion. The old round remains in the event history. Verify that replaying the same request ID and payload creates no additional record. Employees should see only their side and should lose access if their department binding is removed. Check that counts and feedback have not modified any order, quality, inventory or shipping facts. Also test FOLLOW without a count, escalation with a reason, then admin intervention and supervisor acceptance.

For rollback restore the previous service and web files together. Keep all three tables to retain the audit trail.

## Plating dispatch source batches

Apply `migrations/20261218_04_plating_source_batch.sql` to an existing installation before starting the updated backend. It is idempotent and only adds the nullable `source_batch_kind` (`STAMPING_BATCH` / `EXCEPTION` / `SYNTHETIC`) and `source_batch_id` columns plus `idx_plating_line_source` to `mes_plating_dispatch_line`. Existing dispatch lines keep their original `source_batch` string for returns, replates, scanning and handoffs; their two new columns stay `NULL` on purpose and are never backfilled. New dispatches fill `source_batch_kind` for every line, and `source_batch_id` for stamping batches or exception receipts (synthetic `PL-<stageId>-<attemptNo>` sources keep it `NULL`).

Run the script twice on an isolated database and confirm the columns/index exist once, legacy rows still have `NULL` in both columns, and a new dispatch stores the kind/id of its chosen source.

## Plating outbound batch sequence

Apply `migrations/20261218_05_plating_outbound_batch.sql` after `20261218_04_plating_source_batch.sql` to an existing installation before starting the updated backend. It is idempotent: it adds the nullable `outbound_seq` column and the `idx_plating_line_outbound (workorder_id,stage_id,outbound_seq)` index to `mes_plating_dispatch_line` only when they are missing. Normal dispatch lines (`is_remake=0`) are backfilled from their `dispatch_id` order per `workorder_id, stage_id` using `DENSE_RANK()`, so two normal dispatches of the same order and plating stage (for example work order 101116, dispatch lines 4 and 5) become batches 1 and 2. Remake lines (`is_remake=1`) stay `NULL` and never consume a normal batch number. New dispatches take the next number inside the server-side `createDispatch` transaction; clients cannot submit or edit the sequence.

On an isolated database (never a production connection), run the script twice and verify the column/index exist once, historical normal rows are backfilled in order, remake rows are `NULL`, a new dispatch continues the sequence, and the `dispatchSources` preview reports the next batch number. Read-only displays fall back to the derived order for rows whose `outbound_seq` is still `NULL`.

## Unified customer dictionary

Apply `migrations/20261218_06_unified_customer_dictionary.sql` after `20261218_05_plating_outbound_batch.sql` and before starting the updated backend. The script adds an optional customer number, enforces unique nonempty numbers within the customer category, and consolidates the two old customer categories into `customer`. Existing dictionary IDs and historical order text are preserved. Number-only entries retain their original text and number. Staff must verify the relationship before merging them into named customers. If both old categories contain the same text, the migration prioritizes an enabled entry and retains the other original row in its retired category. Enabled duplicate rows contribute aliases when the combined value fits the existing 1024-character limit.

On an isolated database, run the script twice. Verify that only one customer category appears in the API, all original records remain in the database, disabled entries do not appear among order choices, a legacy numeric entry is still searchable, and a named customer can be searched by its number. Verify that a number-only entry can be merged into a named customer, transferring the number if the target has none and preserving search terms. Historical orders must retain their original customer text. A rollback to the former two-category interface requires restoring the pre-upgrade database backup along with the matching backend and frontend versions. Keep a backup before applying the migration.
