ALTER TABLE public.payment_transactions
    ADD COLUMN IF NOT EXISTS razorpay_payment_link_id varchar(100),
    ALTER COLUMN razorpay_order_id DROP NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_payment_transactions_razorpay_link_id
    ON public.payment_transactions (razorpay_payment_link_id);