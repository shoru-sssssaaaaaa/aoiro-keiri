-- 「面倒を減らす」: 面倒だった作業と、AI が出した減らし方の案。帳簿・税額には影響しない
create table chores (
    id         bigserial primary key,
    company_id int         not null references companies (id),
    body       text        not null check (length(trim(body)) > 0),
    -- 減らし方の案の配列。null はまだ案がない
    proposals  jsonb,
    -- AI に案を聞き始めた日時。null は聞いていない。サーバーが止まって残ったものは、時間がたてば聞き直せる
    asked_at   timestamptz,
    -- 案が出なかった理由（書き足してほしいことなど）
    error      text,
    -- 選んだ案の番号（0から）。null は選んでいない
    chosen     int,
    -- 選んだ方法に切り替え終わった日時
    done_at    timestamptz,
    created_by int references users (id),
    created_at timestamptz not null default now(),
    check (chosen is null or proposals is not null),
    check (done_at is null or chosen is not null)
);
create index chores_company_idx on chores (company_id, id);

-- 毎月決まった額の報酬（円）。「早く終わっても報酬は変わらない」と画面に出すため。null は未設定で、何も出さない
alter table companies add column monthly_reward int check (monthly_reward > 0);
