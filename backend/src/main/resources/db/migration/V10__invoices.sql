-- 請求書の作成

-- 請求元（自分）の情報と振込先。次の請求書に自動で入る（InvoiceIssuer の JSON）
create table invoice_profiles (
    company_id int primary key references companies (id),
    issuer     jsonb       not null,
    updated_at timestamptz not null default now()
);

-- 請求書。入力内容は InvoiceInput の JSON（data）にまとめ、一覧・検索に使う値だけを列に持つ
create table invoices (
    id             bigserial primary key,
    company_id     int         not null references companies (id),
    invoice_no     text        not null check (length(trim(invoice_no)) > 0),
    issue_date     date        not null,
    client_name    text        not null,
    data           jsonb       not null,
    -- 税込金額と差引請求額（源泉徴収税額を引いた額）
    total          bigint      not null,
    billed         bigint      not null,
    -- 売上として記帳した仕訳と、入金を記録した仕訳
    entry_id       bigint,
    paid_entry_id  bigint,
    version        int         not null default 1,
    -- 最後に PDF を作った時の version（同じ内容で PDF を二重に作らない）
    issued_version int,
    created_at     timestamptz not null default now(),
    updated_at     timestamptz not null default now(),
    unique (company_id, invoice_no),
    unique (company_id, id),
    foreign key (company_id, entry_id) references journal_entries (company_id, id),
    foreign key (company_id, paid_entry_id) references journal_entries (company_id, id)
);
create index invoices_company_date_idx on invoices (company_id, issue_date);
-- 1つの売上の仕訳にひも付く請求書は1枚だけ
create unique index invoices_entry_idx on invoices (company_id, entry_id) where entry_id is not null;

-- 請求書から作った PDF は証憑として保存する（削除・上書きはしない）
alter table receipts add column invoice_id bigint;
alter table receipts add constraint receipts_invoice_same_company_fk
    foreign key (company_id, invoice_id) references invoices (company_id, id);
create index receipts_invoice_idx on receipts (invoice_id);
