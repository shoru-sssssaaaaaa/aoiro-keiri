-- 撮るだけ受信箱: レシートを先に証憑として保存し、AI の読み取り結果を確かめてから仕訳にする
create table receipt_inbox (
    id            bigserial primary key,
    company_id    int         not null references companies (id),
    receipt_id    bigint      not null unique references receipts (id),
    -- PENDING(読み取り待ち) / ANALYZING(読み取り中) / READY(確認待ち) / FAILED(読み取り失敗) / DONE(仕訳にした) / DISMISSED(経費にしない)
    status        text        not null default 'PENDING'
        check (status in ('PENDING', 'ANALYZING', 'READY', 'FAILED', 'DONE', 'DISMISSED')),
    suggestion    jsonb,
    error         text,
    -- AI に送る縮小画像。読み取りが終わったら消す（原本は receipts 側に残る）
    ai_image      bytea,
    ai_image_type text,
    attempts      int         not null default 0,
    -- 「OK」で作った仕訳（取り消しで消す対象）
    posted_entry_id bigint references journal_entries (id),
    created_by    int references users (id),
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);
create index receipt_inbox_company_status_idx on receipt_inbox (company_id, status);
create index receipt_inbox_pending_idx on receipt_inbox (id) where status = 'PENDING';
