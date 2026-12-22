-- Davranışın kaç yeni ödemeye daha uygulanacağı; NULL ise süresizdir.
ALTER TABLE behavior ADD COLUMN remaining INTEGER CHECK (remaining >= 0);
