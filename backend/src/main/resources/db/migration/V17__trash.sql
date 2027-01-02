-- 証憑と請求書の削除。行もファイルも残し（論理削除）、いつ・だれが消したかを記録する。
-- 電子帳簿保存法施行規則4条1項3号「削除の事実と内容を確認できる」ため、完全には消さない
alter table receipts add column deleted_at timestamptz;
alter table receipts add column deleted_by int references users (id);
alter table invoices add column deleted_at timestamptz;
alter table invoices add column deleted_by int references users (id);

-- 削除した請求書の番号と売上の仕訳は、ほかの請求書で使える
alter table invoices drop constraint invoices_company_id_invoice_no_key;
create unique index invoices_company_no_idx on invoices (company_id, invoice_no) where deleted_at is null;
drop index invoices_entry_idx;
create unique index invoices_entry_idx on invoices (company_id, entry_id) where entry_id is not null and deleted_at is null;
