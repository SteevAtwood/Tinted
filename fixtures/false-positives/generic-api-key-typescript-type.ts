interface Login {
  password: string;
  token: UserToken;
}
const secret = process.env.SECRET;
