-- 「今週のしごと」: 買う物と、期限のある用事。帳簿・税額には影響しない
create table errands (
    id         bigserial primary key,
    company_id int         not null references companies (id),
    -- BUY(買う物) / DEADLINE(期限のある用事)
    kind       text        not null check (kind in ('BUY', 'DEADLINE')),
    title      text        not null check (length(trim(title)) > 0),
    note       text,
    -- 買う場所のリンク（http / https だけ）
    url        text,
    due_on     date,
    -- 買った日時、または期限を知らせた日時。null はこれから
    done_at    timestamptz,
    -- 買ったときのレシート
    receipt_id bigint references receipts (id),
    created_by int references users (id),
    created_at timestamptz not null default now(),
    check (kind <> 'DEADLINE' or due_on is not null)
);
create index errands_open_idx on errands (company_id) where done_at is null;

-- 翌月分の下書きを二重に作らないための目印。
-- 下書きを削除したら next_invoice_id は空に戻り、もう一度すすめる
alter table invoices add column next_invoice_id bigint references invoices (id) on delete set null;
-- 「この月は作らない」と決めた最後の月（月の1日で持つ）。次の月からはまたすすめる
alter table invoices add column next_skipped_month date check (extract(day from next_skipped_month) = 1);
