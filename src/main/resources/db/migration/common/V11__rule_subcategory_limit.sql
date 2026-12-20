ALTER TABLE game_rule_sets ADD COLUMN max_per_subcategory INTEGER NOT NULL DEFAULT 2;
ALTER TABLE game_rule_sets ADD CONSTRAINT ck_rules_subcategory_cap CHECK (max_per_subcategory BETWEEN 1 AND 100);
