ALTER TABLE inventory_stocktaking ADD COLUMN blind_count TINYINT(1) NOT NULL DEFAULT 0 COMMENT '盲盘隐藏账面数及差异';
