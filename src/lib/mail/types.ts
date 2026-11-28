export interface MailMessage {
  uid: number;
  subject: string;
  from: string;
  fromEmail?: string;
  to?: string;
  dateIso: string;
  seen: boolean;
  snippet: string;
  body: string;
}
