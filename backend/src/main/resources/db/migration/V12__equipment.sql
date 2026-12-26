-- 備品の台帳。資産管理番号（テープに書いて現物に貼る番号）を付けた物だけを1つずつ持つ。
-- 減価償却のための fixed_assets とは別で、少額の備品（消耗品費）にも番号を付けられる。帳簿・税額には影響しない
create table equipment (
    id              bigserial primary key,
    company_id      int         not null references companies (id),
    -- 会社の中で重ならない。廃棄した物の番号も使い回さない
    asset_no        text        not null check (length(trim(asset_no)) > 0),
    name            text        not null check (length(trim(name)) > 0),
    acquired_on     date,
    -- 1つあたりの金額
    cost            bigint check (cost is null or cost >= 0),
    location        text,
    memo            text,
    -- 買ったときの仕訳（番号だけ付けた物は null）
    entry_id        bigint,
    -- 最後に棚卸しで現物を確かめた日
    last_checked_on date,
    -- 廃棄・売却した日
    disposed_on     date,
    -- 2人が同時に編集したときに、先の変更を消さないための版
    version         int         not null default 1,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now(),
    unique (company_id, asset_no),
    foreign key (company_id, entry_id) references journal_entries (company_id, id)
);
create index equipment_entry_idx on equipment (entry_id);
