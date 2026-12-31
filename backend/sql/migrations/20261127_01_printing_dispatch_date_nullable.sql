-- Archive dispatch may identify the person and order without a verified dispatch date.
ALTER TABLE mes_print_assignment MODIFY COLUMN source_date DATE NULL;
