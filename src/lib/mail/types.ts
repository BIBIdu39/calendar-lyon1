export interface MailMessage {
  uid: number;
  subject: string;
  from: string;
  dateIso: string;
  seen: boolean;
  snippet: string;
  body: string;
}
