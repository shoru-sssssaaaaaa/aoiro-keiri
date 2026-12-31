-- 「今週の報告」: 頼んだ人（会社管理者）が決めることと、その答え

-- 送ってよいと答えたときの内容（version）。内容を直したら、もう一度聞く
alter table invoices add column send_approved_version int;
-- 取引先に送ったときの内容（version）
alter table invoices add column sent_version int;
-- これまでに PDF を作ったものと売上に記帳したものは、送ったとみなして聞かない
update invoices set sent_version = version where issued_version is not null or entry_id is not null;

-- OK がいる方法に、頼んだ人が OK と答えた日時
alter table chores add column approved_at timestamptz;

-- 期限のある用事を、頼んだ人が済ませた日時（done_at は知らせた日時）
alter table errands add column settled_at timestamptz;
