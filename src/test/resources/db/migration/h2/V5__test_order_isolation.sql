ALTER TABLE portal_order
  ADD COLUMN review_reason VARCHAR(512);
ALTER TABLE portal_order
  ADD COLUMN test_order BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE portal_order
  ADD COLUMN transmission_enabled BOOLEAN NOT NULL DEFAULT FALSE;
