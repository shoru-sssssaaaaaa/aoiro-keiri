-- 取り込んだあと削除した明細（私用の支払いなど）が次の取込で復活しないよう、削除済みの仕訳の取込キーも重複扱いにする
drop index journal_entries_import_key_idx;
create unique index journal_entries_import_key_idx on journal_entries (import_key) where import_key is not null;
